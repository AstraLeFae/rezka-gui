package core

import (
	"bytes"
	"context"
	"fmt"
	"io"
	"log"
	"net/http"
	"sync"
	"sync/atomic"
	"time"
)

// The video servers (or a VPN on the way) often let one connection crawl while
// the next one is fast. A relay watches the speed and, when it drops, asks for
// the rest over a second connection; whichever is ahead feeds the player.
const (
	relayMin    = 256 << 10       // smaller answers are simply copied
	relayAhead  = 2 << 20         // speed matters for the next 2 MB at most
	relaySlow   = 3 * time.Second // slower than this for those bytes: get help
	relayGrace  = 2 * time.Second // time a new connection gets to show its speed
	relayTick   = 250 * time.Millisecond
	relayWindow = 8 // ticks the speed is measured over
	relayFails  = 4 // broken connections in a row before giving up
)

type relay struct {
	mu      sync.Mutex
	w       io.Writer
	at, end int64 // next byte for the player, and the end of the answer
	lead    int   // attempt that delivered last
	blocked time.Duration
	slow    time.Duration
	grace   time.Duration
	werr    error
}

// accept passes on the part of chunk the player has not seen yet.
func (r *relay) accept(id int, pos int64, chunk []byte) bool {
	r.mu.Lock()
	defer r.mu.Unlock()
	if r.werr != nil || r.at >= r.end {
		return false
	}
	if next := pos + int64(len(chunk)); next > r.at {
		part := chunk[r.at-pos:]
		part = part[:min(int64(len(part)), r.end-r.at)]
		start := time.Now()
		_, r.werr = r.w.Write(part)
		r.blocked += time.Since(start)
		r.at += int64(len(part))
		r.lead = id
	}
	return r.werr == nil && r.at < r.end
}

type attempt struct {
	id     int
	cancel context.CancelFunc
}

// run copies bytes [at, end) to w. first is an open answer that starts at `at`;
// open asks for the rest from the given offset and returns where the answer starts.
func (r *relay) run(ctx context.Context, first io.ReadCloser, open func(context.Context, int64) (io.ReadCloser, int64, error)) error {
	ctx, stop := context.WithCancel(ctx)
	var wg sync.WaitGroup
	defer wg.Wait()
	defer stop()
	ended := make(chan int, 64)
	var active []attempt
	ids := 0
	launch := func(from int64, body io.ReadCloser) {
		ids++
		id := ids
		actx, cancel := context.WithCancel(ctx)
		active = append(active, attempt{id, cancel})
		wg.Add(1)
		go func() {
			defer wg.Done()
			defer func() {
				select {
				case ended <- id:
				case <-ctx.Done():
				}
			}()
			if body == nil {
				var err error
				if body, from, err = open(actx, from); err != nil {
					return
				}
			}
			defer body.Close()
			defer context.AfterFunc(actx, func() { body.Close() })()
			buf := make([]byte, 64<<10)
			for {
				n, err := body.Read(buf)
				if n > 0 && !r.accept(id, from, buf[:n]) {
					return
				}
				from += int64(n)
				if err != nil {
					return
				}
			}
		}()
	}
	state := func() (at int64, lead int, blocked time.Duration, done bool, err error) {
		r.mu.Lock()
		defer r.mu.Unlock()
		return r.at, r.lead, r.blocked, r.at >= r.end, r.werr
	}

	type sample struct {
		at   int64
		busy time.Duration // time spent waiting for the network, not for the player
	}
	launch(r.at, first)
	begun := time.Now()
	seen := []sample{{at: r.at}}
	fails, failedAt := 0, r.at
	grace := r.grace // grows while help doesn't help, so a slow line isn't flooded
	quiet := time.Now().Add(grace)
	tick := time.NewTicker(relayTick)
	defer tick.Stop()
	for {
		select {
		case <-ctx.Done():
			return ctx.Err()
		case id := <-ended:
			for i, a := range active {
				if a.id == id {
					a.cancel()
					active = append(active[:i], active[i+1:]...)
					break
				}
			}
			at, _, _, done, err := state()
			if done || err != nil {
				return err
			}
			if len(active) == 0 { // broken off: go on from the same place
				if at > failedAt {
					fails, failedAt = 0, at
				}
				if fails++; fails > relayFails {
					return fmt.Errorf("соединение оборвалось на %d из %d", at, r.end)
				}
				launch(at, nil)
				quiet = time.Now().Add(grace)
			}
		case <-tick.C:
			// The lock is held while the player is not reading; then speed says nothing.
			if !r.mu.TryLock() {
				continue
			}
			at, lead, blocked, done, werr := r.at, r.lead, r.blocked, r.at >= r.end, r.werr
			r.mu.Unlock()
			if done || werr != nil {
				return werr
			}
			seen = append(seen, sample{at, time.Since(begun) - blocked})
			if len(seen) > relayWindow {
				seen = seen[1:]
			}
			old, now := seen[0], seen[len(seen)-1]
			busy := now.busy - old.busy
			if busy < 700*time.Millisecond {
				continue
			}
			need := min(r.end-at, relayAhead)
			fine := time.Duration(float64(need)/float64(max(now.at-old.at, 1))*float64(busy)) <= r.slow
			if fine {
				grace = r.grace
				for _, a := range active { // the helper won or was not needed
					if a.id != lead && lead != 0 {
						a.cancel()
					}
				}
				continue
			}
			if time.Now().Before(quiet) {
				continue
			}
			if len(active) >= 2 { // replace the one that is behind
				for _, a := range active {
					if a.id != lead {
						a.cancel()
						break
					}
				}
			}
			launch(at, nil)
			quiet = time.Now().Add(grace)
			grace = min(grace*3/2, 16*time.Second)
		}
	}
}

// openRange asks for the bytes from the given offset to the end (exclusive).
func (m *media) openRange(req *http.Request, end int64) func(context.Context, int64) (io.ReadCloser, int64, error) {
	return func(ctx context.Context, from int64) (io.ReadCloser, int64, error) {
		next := req.Clone(ctx)
		next.Header.Set("Range", fmt.Sprintf("bytes=%d-%d", from, end-1))
		res, err := m.client.Do(next)
		if err != nil {
			return nil, 0, err
		}
		var start int64
		switch res.StatusCode {
		case http.StatusOK: // no ranges here: the answer starts over
		case http.StatusPartialContent:
			if _, err := fmt.Sscanf(res.Header.Get("Content-Range"), "bytes %d-", &start); err != nil || start > from {
				res.Body.Close()
				return nil, 0, fmt.Errorf("bad Content-Range %q", res.Header.Get("Content-Range"))
			}
		default:
			res.Body.Close()
			return nil, 0, fmt.Errorf("status %d", res.StatusCode)
		}
		return res.Body, start, nil
	}
}

// Video segments come in parts over a few connections, so one slow connection
// holds up a quarter of a segment and only that quarter is asked for again.
const (
	partSize    = 512 << 10
	partWorkers = 4
	partGrace   = 1200 * time.Millisecond
	segmentMax  = 32 << 20
)

// segment serves a whole segment; false means the server can't do parts and nothing was sent.
func (m *media) segment(w http.ResponseWriter, req *http.Request) bool {
	ctx, stop := context.WithCancel(req.Context())
	defer stop()
	probe := req.Clone(ctx)
	probe.Header.Set("Range", fmt.Sprintf("bytes=0-%d", partSize-1))
	res, err := m.do(probe)
	if err != nil {
		return false
	}
	var from, last, size int64
	_, err = fmt.Sscanf(res.Header.Get("Content-Range"), "bytes %d-%d/%d", &from, &last, &size)
	if res.StatusCode != http.StatusPartialContent || err != nil || from != 0 || size <= 0 || size > segmentMax {
		res.Body.Close()
		return false
	}
	type part struct {
		buf  bytes.Buffer
		done chan error
	}
	var parts []*part
	for at := int64(0); at < size; at += partSize {
		parts = append(parts, &part{done: make(chan error, 1)})
	}
	var next atomic.Int64
	var wg sync.WaitGroup
	defer wg.Wait()
	defer stop()
	for range min(partWorkers, len(parts)) {
		wg.Add(1)
		go func() {
			defer wg.Done()
			for {
				i := next.Add(1) - 1
				if i >= int64(len(parts)) {
					return
				}
				at := i * partSize
				end := min(at+partSize, size)
				job := &relay{w: &parts[i].buf, at: at, end: end, slow: partGrace, grace: partGrace}
				var first io.ReadCloser
				if i == 0 {
					first = res.Body
				}
				parts[i].done <- job.run(ctx, first, m.openRange(req, end))
			}
		}()
	}
	w.Header().Set("Content-Type", res.Header.Get("Content-Type"))
	w.Header().Set("Content-Length", fmt.Sprint(size))
	w.Header().Set("Cache-Control", "max-age=600")
	w.WriteHeader(http.StatusOK)
	for _, p := range parts {
		select {
		case err := <-p.done:
			if err != nil {
				if ctx.Err() == nil {
					log.Print("media: ", err)
				}
				return true // the short answer makes the player ask again
			}
			if _, err := w.Write(p.buf.Bytes()); err != nil {
				return true
			}
			p.buf = bytes.Buffer{}
		case <-ctx.Done():
			return true
		}
	}
	return true
}
