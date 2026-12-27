package core

import (
	"bytes"
	"crypto/sha256"
	"fmt"
	"io"
	"net/http"
	"net/http/httptest"
	"sync/atomic"
	"testing"
	"time"
)

// flaky serves data; behave decides how each connection treats its bytes.
func flaky(t *testing.T, data []byte, ranges bool, behave func(n int32, w http.ResponseWriter, part []byte)) (*httptest.Server, *atomic.Int32) {
	var count atomic.Int32
	s := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		n := count.Add(1)
		start, end := 0, len(data)-1
		if h := r.Header.Get("Range"); h != "" && ranges {
			fmt.Sscanf(h, "bytes=%d-%d", &start, &end)
			end = min(end, len(data)-1)
			w.Header().Set("Content-Range", fmt.Sprintf("bytes %d-%d/%d", start, end, len(data)))
			w.Header().Set("Content-Length", fmt.Sprint(end-start+1))
			w.WriteHeader(206)
		} else {
			w.Header().Set("Content-Length", fmt.Sprint(len(data)))
		}
		behave(n, w, data[start:end+1])
	}))
	t.Cleanup(s.Close)
	return s, &count
}

func crawl(w http.ResponseWriter, part []byte) {
	for len(part) > 0 {
		n := min(len(part), 4000)
		if _, err := w.Write(part[:n]); err != nil {
			return
		}
		w.(http.Flusher).Flush()
		part = part[n:]
		time.Sleep(100 * time.Millisecond)
	}
}

func fetch(t *testing.T, target, ranges string) ([]byte, time.Duration) {
	m, err := startMedia(func() string { return "" }, nil)
	if err != nil {
		t.Fatal(err)
	}
	req, _ := http.NewRequest("GET", m.wrap(target), nil)
	if ranges != "" {
		req.Header.Set("Range", ranges)
	}
	begun := time.Now()
	res, err := http.DefaultClient.Do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	body, err := io.ReadAll(res.Body)
	if err != nil {
		t.Fatal(err)
	}
	return body, time.Since(begun)
}

func sample(n int) []byte {
	data := make([]byte, 0, n+32)
	for i := 0; len(data) < n; i++ {
		sum := sha256.Sum256([]byte(fmt.Sprint(i)))
		data = append(data, sum[:]...)
	}
	return data[:n]
}

func TestRelay(t *testing.T) {
	data := sample(2_000_000)
	firstCrawls := func(n int32, w http.ResponseWriter, part []byte) {
		if n == 1 {
			crawl(w, part)
		} else {
			w.Write(part)
		}
	}
	for _, ranges := range []bool{true, false} {
		t.Run(fmt.Sprint("slow connection gets help, ranges=", ranges), func(t *testing.T) {
			t.Parallel()
			s, _ := flaky(t, data, ranges, firstCrawls)
			body, took := fetch(t, s.URL, "")
			if !bytes.Equal(body, data) || took > 6*time.Second {
				t.Fatal(len(body), took)
			}
		})
	}
	t.Run("segment in parts, half of the connections crawl", func(t *testing.T) {
		t.Parallel()
		s, _ := flaky(t, data, true, func(n int32, w http.ResponseWriter, part []byte) {
			if n%2 == 1 {
				crawl(w, part)
			} else {
				w.Write(part)
			}
		})
		if body, took := fetch(t, s.URL+"/1.ts", ""); !bytes.Equal(body, data) || took > 5*time.Second {
			t.Fatal(len(body), took)
		}
	})
	t.Run("segment without ranges", func(t *testing.T) {
		t.Parallel()
		s, _ := flaky(t, data, false, func(_ int32, w http.ResponseWriter, part []byte) { w.Write(part) })
		if body, _ := fetch(t, s.URL+"/1.ts", ""); !bytes.Equal(body, data) {
			t.Fatal(len(body))
		}
	})
	t.Run("small segment", func(t *testing.T) {
		t.Parallel()
		s, _ := flaky(t, data[:1000], true, func(_ int32, w http.ResponseWriter, part []byte) { w.Write(part[:min(len(part), 1000)]) })
		if body, _ := fetch(t, s.URL+"/1.ts", ""); !bytes.Equal(body, data[:1000]) {
			t.Fatal(len(body))
		}
	})
	t.Run("part of a file", func(t *testing.T) {
		t.Parallel()
		s, _ := flaky(t, data, true, firstCrawls)
		if body, _ := fetch(t, s.URL, "bytes=500000-1799999"); !bytes.Equal(body, data[500000:1800000]) {
			t.Fatal(len(body))
		}
	})
	t.Run("broken connection continues", func(t *testing.T) {
		t.Parallel()
		s, count := flaky(t, data, true, func(n int32, w http.ResponseWriter, part []byte) {
			if n < 4 {
				w.Write(part[:300_000])
				w.(http.Flusher).Flush()
				panic(http.ErrAbortHandler)
			}
			w.Write(part)
		})
		if body, _ := fetch(t, s.URL, ""); !bytes.Equal(body, data) || count.Load() != 4 {
			t.Fatal(len(body), count.Load())
		}
	})
	t.Run("fast connection stays alone", func(t *testing.T) {
		t.Parallel()
		s, count := flaky(t, data, true, func(_ int32, w http.ResponseWriter, part []byte) { w.Write(part) })
		if body, _ := fetch(t, s.URL, ""); !bytes.Equal(body, data) || count.Load() != 1 {
			t.Fatal(len(body), count.Load())
		}
	})
	t.Run("paused player is not a slow server", func(t *testing.T) {
		t.Parallel()
		big := sample(40_000_000)
		s, count := flaky(t, big, true, func(_ int32, w http.ResponseWriter, part []byte) { w.Write(part) })
		m, _ := startMedia(func() string { return "" }, nil)
		res, err := http.Get(m.wrap(s.URL))
		if err != nil {
			t.Fatal(err)
		}
		defer res.Body.Close()
		time.Sleep(5 * time.Second)
		if body, _ := io.ReadAll(res.Body); !bytes.Equal(body, big) || count.Load() != 1 {
			t.Fatal(len(body), count.Load())
		}
	})
}

func TestSilentServerIsAskedAgain(t *testing.T) {
	var calls atomic.Int32
	server := httptest.NewServer(http.HandlerFunc(func(w http.ResponseWriter, r *http.Request) {
		if calls.Add(1) == 1 {
			<-r.Context().Done()
			return
		}
		io.WriteString(w, "ok")
	}))
	defer server.Close()
	m := &media{client: server.Client()}
	req, _ := http.NewRequest(http.MethodGet, server.URL, nil)
	begun := time.Now()
	res, err := m.do(req)
	if err != nil {
		t.Fatal(err)
	}
	defer res.Body.Close()
	body, err := io.ReadAll(res.Body)
	if err != nil || string(body) != "ok" || time.Since(begun) > 4*time.Second {
		t.Fatalf("%q, %v after %v", body, err, time.Since(begun))
	}
}
