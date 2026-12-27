package core

import (
	"bytes"
	"context"
	"crypto/rand"
	"crypto/subtle"
	"encoding/hex"
	"errors"
	"io"
	"net"
	"net/http"
	"strconv"
	"sync"
	"sync/atomic"
	"time"
)

// Direct opens connections past providers that block a site by the name in the first message
// of a TLS connection: they drop the message, and the connection just hangs. An ordinary
// connection goes first; if the server stays silent, a second one carries the same message as
// two TLS records, with the name cut in half. The encryption itself is not touched.
type Direct struct {
	on    atomic.Bool
	dial  func(ctx context.Context, network, addr string) (net.Conn, error)
	cut   sync.Map // hosts that only answered the split message
	proxy string   // address of the local entrance for code that opens connections itself
}

const (
	directAfter = 1200 * time.Millisecond // a silent server gets the second connection
	helloMax    = 5 + 16<<10
)

func newDirect() *Direct {
	d := &Direct{dial: (&net.Dialer{Timeout: 10 * time.Second, KeepAlive: 30 * time.Second}).DialContext}
	d.on.Store(true)
	return d
}

// SetEnabled turns the second way on or off for new connections.
func (d *Direct) SetEnabled(on bool) { d.on.Store(on) }

// DialContext fits http.Transport.
func (d *Direct) DialContext(ctx context.Context, network, addr string) (net.Conn, error) {
	conn, err := d.dial(ctx, network, addr)
	host, port, splitErr := net.SplitHostPort(addr)
	if err != nil || !d.on.Load() || splitErr != nil || port != "443" || net.ParseIP(host) != nil {
		return conn, err
	}
	life, end := context.WithCancel(context.Background())
	return &directConn{Conn: conn, d: d, host: host, network: network, addr: addr, life: life, end: end, ready: make(chan struct{})}, nil
}

// directConn holds the first message until one of the connections answers it.
type directConn struct {
	net.Conn // the first connection, then the one that answered
	d        *Direct
	host     string
	network  string
	addr     string
	life     context.Context
	end      context.CancelFunc

	hello   []byte
	mu      sync.Mutex
	settled bool          // the message is complete, or nobody needs it any more
	ready   chan struct{} // closed when Conn, early and err are final
	early   []byte        // the answer's first bytes
	err     error
	read    time.Time // deadlines set before that
	write   time.Time
}

func (c *directConn) Write(b []byte) (int, error) {
	c.mu.Lock()
	settled := c.settled
	c.mu.Unlock()
	if settled {
		<-c.ready
		if c.err != nil {
			return 0, c.err
		}
		return c.Conn.Write(b)
	}
	c.hello = append(c.hello, b...)
	h := c.hello
	if h[0] == 22 && len(h) < helloMax && (len(h) < 5 || len(h) < 5+int(h[3])<<8+int(h[4])) {
		return len(b), nil // not all of it yet
	}
	c.mu.Lock()
	c.settled = true
	c.mu.Unlock()
	if h[0] != 22 || len(h) != 5+int(h[3])<<8+int(h[4]) { // not what we know: leave it alone
		_, err := c.Conn.Write(h)
		c.finish(c.Conn, nil, err)
	} else {
		c.finish(c.race(h))
	}
	if c.err != nil {
		return 0, c.err
	}
	return len(b), nil
}

func (c *directConn) finish(conn net.Conn, early []byte, err error) {
	c.mu.Lock()
	defer c.mu.Unlock()
	if err == nil && c.life.Err() != nil {
		conn.Close()
		err = net.ErrClosed
	}
	if err == nil {
		c.Conn, c.early = conn, early
		if !c.read.IsZero() {
			conn.SetReadDeadline(c.read)
		}
		if !c.write.IsZero() {
			conn.SetWriteDeadline(c.write)
		}
	}
	c.err = err
	close(c.ready)
}

// race sends the message both ways, the one that worked last time first.
func (c *directConn) race(hello []byte) (net.Conn, []byte, error) {
	type answer struct {
		conn  net.Conn
		split bool
		early []byte
		err   error
	}
	parts := splitHello(hello, c.host)
	_, known := c.d.cut.Load(c.host)
	answers := make(chan answer, 2)
	ctx, stop := context.WithCancel(c.life)
	defer stop()
	ask := func(conn net.Conn, split bool) {
		a := answer{conn: conn, split: split}
		if a.conn == nil {
			if a.conn, a.err = c.d.dial(ctx, c.network, c.addr); a.err != nil {
				answers <- a
				return
			}
		}
		undo := context.AfterFunc(ctx, func() { a.conn.Close() })
		message := hello
		if split {
			message = parts
		}
		if _, a.err = a.conn.Write(message); a.err == nil {
			buf := make([]byte, 4<<10)
			var n int
			n, a.err = a.conn.Read(buf)
			a.early = buf[:n]
			if n > 0 {
				a.err = nil
				if buf[0] != 22 {
					a.err = errors.New("tls: сервер отклонил соединение")
				}
			}
		}
		if !undo() && a.err == nil {
			a.err = context.Canceled
		}
		if a.err != nil {
			a.conn.Close()
		}
		answers <- a
	}
	go ask(c.Conn, known && parts != nil)
	asked, left := 1, 1
	second := func() {
		if asked == 1 && parts != nil {
			asked, left = 2, left+1
			go ask(nil, !known)
		}
	}
	late := time.NewTimer(directAfter)
	defer late.Stop()
	var failure error
	for {
		select {
		case <-late.C:
			second()
		case <-c.life.Done():
			return nil, nil, net.ErrClosed
		case a := <-answers:
			left--
			if a.err == nil {
				if a.split {
					c.d.cut.Store(c.host, true)
				} else {
					c.d.cut.Delete(c.host)
				}
				if left > 0 { // the other one is closed by stop, unless it has just made it
					go func() {
						if other := <-answers; other.err == nil {
							other.conn.Close()
						}
					}()
				}
				return a.conn, a.early, nil
			}
			if failure == nil {
				failure = a.err
			}
			second()
			if left == 0 {
				return nil, nil, failure
			}
		}
	}
}

// splitHello makes two records out of one; nil if the name is not there to be cut.
func splitHello(hello []byte, host string) []byte {
	at := bytes.Index(hello, []byte(host))
	if at < 6 {
		return nil
	}
	at += len(host) / 2
	record := func(p []byte) []byte {
		return append([]byte{hello[0], hello[1], hello[2], byte(len(p) >> 8), byte(len(p))}, p...)
	}
	return append(record(hello[5:at]), record(hello[at:])...)
}

func (c *directConn) Read(b []byte) (int, error) {
	<-c.ready
	if c.err != nil {
		return 0, c.err
	}
	if len(c.early) > 0 {
		n := copy(b, c.early)
		c.early = c.early[n:]
		return n, nil
	}
	return c.Conn.Read(b)
}

func (c *directConn) Close() error {
	c.end()
	c.mu.Lock()
	defer c.mu.Unlock()
	select {
	case <-c.ready:
	default:
		if !c.settled { // otherwise Write is about to do this
			c.settled, c.err = true, net.ErrClosed
			close(c.ready)
		}
	}
	return c.Conn.Close()
}

func (c *directConn) SetDeadline(t time.Time) error {
	return errors.Join(c.SetReadDeadline(t), c.SetWriteDeadline(t))
}

func (c *directConn) SetReadDeadline(t time.Time) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.read = t
	return c.Conn.SetReadDeadline(t)
}

func (c *directConn) SetWriteDeadline(t time.Time) error {
	c.mu.Lock()
	defer c.mu.Unlock()
	c.write = t
	return c.Conn.SetWriteDeadline(t)
}

// entrance starts a SOCKS5 server on loopback for the site library, which accepts nothing but a
// proxy address. The password keeps other programs out. Empty when it can't or must not be used.
func (d *Direct) entrance() string {
	probe, _ := http.NewRequest(http.MethodGet, "https://example.com", nil)
	if own, err := http.ProxyFromEnvironment(probe); own != nil || err != nil {
		return "" // the user has a proxy already
	}
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return ""
	}
	secret := make([]byte, 16)
	rand.Read(secret)
	password := hex.EncodeToString(secret)
	go func() {
		for {
			conn, err := listener.Accept()
			if err != nil {
				return
			}
			go d.serve(conn, password)
		}
	}()
	return "socks5://rezka:" + password + "@" + listener.Addr().String()
}

func (d *Direct) serve(conn net.Conn, password string) {
	defer conn.Close()
	conn.SetDeadline(time.Now().Add(15 * time.Second))
	take := func(n int) []byte {
		b := make([]byte, n)
		if _, err := io.ReadFull(conn, b); err != nil {
			return nil
		}
		return b
	}
	field := func() []byte {
		if n := take(1); n != nil {
			return take(int(n[0]))
		}
		return nil
	}
	if v := take(1); v == nil || v[0] != 5 || !bytes.Contains(field(), []byte{2}) {
		return
	}
	conn.Write([]byte{5, 2})
	if v := take(1); v == nil || v[0] != 1 || field() == nil {
		return
	}
	if subtle.ConstantTimeCompare(field(), []byte(password)) != 1 {
		conn.Write([]byte{1, 1})
		return
	}
	conn.Write([]byte{1, 0})
	head := take(4)
	if head == nil || head[1] != 1 {
		return
	}
	var host string
	switch head[3] {
	case 1:
		host = net.IP(take(4)).String()
	case 3:
		host = string(field())
	case 4:
		host = net.IP(take(16)).String()
	}
	port := take(2)
	if port == nil {
		return
	}
	target, err := d.DialContext(context.Background(), "tcp", net.JoinHostPort(host, strconv.Itoa(int(port[0])<<8+int(port[1]))))
	if err != nil {
		conn.Write([]byte{5, 4, 0, 1, 0, 0, 0, 0, 0, 0})
		return
	}
	defer target.Close()
	conn.Write([]byte{5, 0, 0, 1, 0, 0, 0, 0, 0, 0})
	conn.SetDeadline(time.Time{})
	done := make(chan struct{}, 2)
	go func() { io.Copy(target, conn); done <- struct{}{} }()
	go func() { io.Copy(conn, target); done <- struct{}{} }()
	<-done
}
