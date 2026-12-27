package core

import (
	"bytes"
	"context"
	"crypto/tls"
	"crypto/x509"
	"io"
	"net"
	"net/http"
	"net/http/httptest"
	"net/url"
	"strings"
	"testing"
	"time"
)

const blockedHost = "example.com" // the test server's certificate is made for it

// provider stands between the client and the server; judge decides what happens to the first packet.
func provider(t *testing.T, server string, judge func(first []byte) string) string {
	l, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		t.Fatal(err)
	}
	t.Cleanup(func() { l.Close() })
	go func() {
		for {
			c, err := l.Accept()
			if err != nil {
				return
			}
			go func() {
				defer c.Close()
				first := make([]byte, 32<<10)
				n, err := c.Read(first)
				if err != nil {
					return
				}
				switch judge(first[:n]) {
				case "drop":
					io.Copy(io.Discard, c)
					return
				case "reset":
					return
				}
				s, err := net.Dial("tcp", server)
				if err != nil {
					return
				}
				defer s.Close()
				s.Write(first[:n])
				go io.Copy(s, c)
				io.Copy(c, s)
			}()
		}
	}()
	return l.Addr().String()
}

func setup(t *testing.T, judge func([]byte) string) (*Direct, *http.Client, *http.Client) {
	big := strings.Repeat("rezka", 200_000)
	server := httptest.NewTLSServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		io.Copy(io.Discard, r.Body)
		io.WriteString(w, big)
	}))
	t.Cleanup(server.Close)
	road := provider(t, server.Listener.Addr().String(), judge)
	d := newDirect()
	d.dial = func(ctx context.Context, network, _ string) (net.Conn, error) {
		return (&net.Dialer{}).DialContext(ctx, network, road)
	}
	pool := x509.NewCertPool()
	pool.AddCert(server.Certificate())
	conf := &tls.Config{RootCAs: pool}
	straight := &http.Client{Timeout: 6 * time.Second, Transport: &http.Transport{DialContext: d.DialContext, TLSClientConfig: conf, DisableKeepAlives: true}}
	through, _ := url.Parse(d.entrance())
	proxied := &http.Client{Timeout: 6 * time.Second, Transport: &http.Transport{Proxy: http.ProxyURL(through), TLSClientConfig: conf, DisableKeepAlives: true}}
	return d, straight, proxied
}

func download(t *testing.T, c *http.Client) time.Duration {
	t.Helper()
	start := time.Now()
	res, err := c.Post("https://"+blockedHost+"/", "text/plain", strings.NewReader(strings.Repeat("x", 100_000)))
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	body, err := io.ReadAll(res.Body)
	if err != nil || len(body) != 1_000_000 {
		t.Fatalf("%d bytes, %v", len(body), err)
	}
	return time.Since(start)
}

func byName(verdict string) func([]byte) string {
	return func(first []byte) string {
		if bytes.Contains(first, []byte(blockedHost)) {
			return verdict
		}
		return ""
	}
}

func TestDirectPassesABlockByName(t *testing.T) {
	for _, verdict := range []string{"drop", "reset"} {
		t.Run(verdict, func(t *testing.T) {
			t.Parallel()
			d, straight, proxied := setup(t, byName(verdict))
			download(t, straight)
			if _, ok := d.cut.Load(blockedHost); !ok {
				t.Error("the working way is not remembered")
			}
			if took := download(t, straight); took > directAfter {
				t.Errorf("second time took %v", took)
			}
			download(t, proxied)
		})
	}
}

func TestDirectLeavesOpenSitesAlone(t *testing.T) {
	d, straight, proxied := setup(t, func(first []byte) string {
		if !bytes.Contains(first, []byte(blockedHost)) {
			t.Error("the name was cut without need")
		}
		return ""
	})
	download(t, straight)
	download(t, proxied)
	if _, ok := d.cut.Load(blockedHost); ok {
		t.Error("remembered as blocked")
	}
}

func TestDirectReturnsToTheOrdinaryWay(t *testing.T) {
	d, straight, _ := setup(t, func(first []byte) string { // a server that can't join records
		if bytes.Contains(first, []byte(blockedHost)) {
			return ""
		}
		return "drop"
	})
	d.cut.Store(blockedHost, true)
	download(t, straight)
	if _, ok := d.cut.Load(blockedHost); ok {
		t.Error("still remembered as blocked")
	}
}

func TestDirectOffAndCancelled(t *testing.T) {
	d, straight, _ := setup(t, byName("drop"))
	ctx, cancel := context.WithTimeout(context.Background(), 300*time.Millisecond)
	defer cancel()
	req, _ := http.NewRequestWithContext(ctx, http.MethodGet, "https://"+blockedHost+"/", nil)
	if _, err := straight.Do(req); err == nil {
		t.Error("cancelled request succeeded")
	}
	d.SetEnabled(false)
	straight.Timeout = 1800 * time.Millisecond
	if _, err := straight.Get("https://" + blockedHost + "/"); err == nil {
		t.Error("passed although switched off")
	}
}

func TestEntranceNeedsThePassword(t *testing.T) {
	_, _, proxied := setup(t, byName(""))
	proxied.Transport.(*http.Transport).Proxy = func(r *http.Request) (*url.URL, error) {
		u, _ := url.Parse(newDirect().entrance())
		u.User = url.UserPassword("rezka", "wrong")
		return u, nil
	}
	if _, err := proxied.Get("https://" + blockedHost + "/"); err == nil {
		t.Error("let in with a wrong password")
	}
}
