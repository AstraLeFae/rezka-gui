package core

import (
	"bufio"
	"context"
	"crypto/rand"
	"encoding/hex"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"regexp"
	"strings"
	"time"
)

const (
	tries      = 4
	hedgeAfter = 2 * time.Second
)

const userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36"

// media streams video and subtitles to the player and helps slow connections along. It listens on loopback behind a random path.
type media struct {
	prefix  string // http://127.0.0.1:port/token
	referer func() string
	client  *http.Client
}

func startMedia(referer func() string, dial func(ctx context.Context, network, addr string) (net.Conn, error)) (*media, error) {
	token := make([]byte, 16)
	rand.Read(token)
	listener, err := net.Listen("tcp", "127.0.0.1:0")
	if err != nil {
		return nil, err
	}
	transport := http.DefaultTransport.(*http.Transport).Clone()
	transport.ResponseHeaderTimeout = 8 * time.Second // do asks again
	transport.DialContext = dial
	transport.MaxIdleConnsPerHost = 8
	path := "/" + hex.EncodeToString(token)
	m := &media{prefix: "http://" + listener.Addr().String() + path, referer: referer, client: &http.Client{Transport: transport}}
	mux := http.NewServeMux()
	mux.Handle(path, m)
	go http.Serve(listener, mux)
	return m, nil
}

func (m *media) wrap(target string) string {
	if target == "" {
		return ""
	}
	return m.prefix + "?u=" + url.QueryEscape(target)
}

var playlistURI = regexp.MustCompile(`URI="([^"]+)"`)

func (m *media) ServeHTTP(w http.ResponseWriter, r *http.Request) {
	w.Header().Set("Access-Control-Allow-Origin", "*")
	w.Header().Set("Access-Control-Expose-Headers", "Content-Length, Content-Range")
	if r.Method == http.MethodOptions {
		w.Header().Set("Access-Control-Allow-Headers", "Range")
		w.Header().Set("Access-Control-Allow-Private-Network", "true")
		return
	}
	target, err := url.Parse(r.URL.Query().Get("u"))
	if err != nil || target.Host == "" || (target.Scheme != "https" && target.Scheme != "http") {
		http.Error(w, "bad address", http.StatusBadRequest)
		return
	}
	req, err := http.NewRequestWithContext(r.Context(), http.MethodGet, target.String(), nil)
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadRequest)
		return
	}
	req.Header.Set("User-Agent", userAgent)
	if ref := m.referer(); ref != "" {
		req.Header.Set("Referer", ref+"/")
	}
	if v := r.Header.Get("Range"); v != "" {
		req.Header.Set("Range", v)
	}
	if req.Header.Get("Range") == "" && strings.HasSuffix(target.Path, ".ts") && m.segment(w, req) {
		return
	}
	res, err := m.do(req)
	if err != nil {
		http.Error(w, err.Error(), http.StatusBadGateway)
		return
	}
	defer res.Body.Close()
	kind := res.Header.Get("Content-Type")
	final := res.Request.URL // relative links count from the address after redirects
	if res.StatusCode == http.StatusOK && (strings.Contains(strings.ToLower(kind), "mpegurl") || strings.HasSuffix(final.Path, ".m3u8")) {
		w.Header().Set("Content-Type", "application/vnd.apple.mpegurl")
		w.Header().Set("Cache-Control", "max-age=600")
		m.rewritePlaylist(w, res.Body, final)
		return
	}
	for _, name := range []string{"Content-Type", "Content-Length", "Content-Range", "Accept-Ranges"} {
		if v := res.Header.Get(name); v != "" {
			w.Header().Set(name, v)
		}
	}
	if strings.HasPrefix(kind, "image/") {
		w.Header().Set("Cache-Control", "max-age=86400")
	}
	w.WriteHeader(res.StatusCode)
	var start int64
	if res.StatusCode == http.StatusPartialContent {
		if _, err := fmt.Sscanf(res.Header.Get("Content-Range"), "bytes %d-", &start); err != nil {
			start = -1
		}
	}
	if res.ContentLength < relayMin || start < 0 || res.StatusCode >= 300 {
		io.Copy(w, res.Body)
		return
	}
	end := start + res.ContentLength
	job := &relay{w: w, at: start, end: end, slow: relaySlow, grace: relayGrace}
	if err := job.run(r.Context(), res.Body, m.openRange(req, end)); err != nil && r.Context().Err() == nil {
		log.Print("media: ", err)
	}
}

// do repeats a request that got no answer. A silent server gets the second one while the first
// is still waiting: often only one connection hangs.
func (m *media) do(req *http.Request) (*http.Response, error) {
	type answer struct {
		id  int
		res *http.Response
		err error
	}
	answers := make(chan answer, tries)
	var cancels []context.CancelFunc
	ask := func() {
		id := len(cancels)
		ctx, cancel := context.WithCancel(req.Context())
		cancels = append(cancels, cancel)
		go func() {
			res, err := m.client.Do(req.Clone(ctx))
			answers <- answer{id, res, err}
		}()
	}
	ask()
	waiting := 1
	late := time.NewTicker(hedgeAfter)
	defer late.Stop()
	for {
		select {
		case <-late.C:
			if len(cancels) < tries {
				ask()
				waiting++
			}
		case got := <-answers:
			waiting--
			if got.err != nil {
				cancels[got.id]()
				if len(cancels) < tries && req.Context().Err() == nil {
					ask()
					waiting++
				} else if waiting == 0 {
					return nil, got.err
				}
				continue
			}
			for id, cancel := range cancels {
				if id != got.id {
					cancel()
				}
			}
			go func() { // answers that came too late
				for range waiting {
					if other := <-answers; other.res != nil {
						other.res.Body.Close()
					}
				}
			}()
			context.AfterFunc(req.Context(), cancels[got.id])
			return got.res, nil
		}
	}
}

func (m *media) rewritePlaylist(w io.Writer, body io.Reader, base *url.URL) {
	absolute := func(raw string) string {
		if u, err := base.Parse(raw); err == nil {
			return m.wrap(u.String())
		}
		return raw
	}
	lines := bufio.NewScanner(body)
	lines.Buffer(nil, 1<<20)
	for lines.Scan() {
		line := strings.TrimSpace(lines.Text())
		if strings.HasPrefix(line, "#") {
			line = playlistURI.ReplaceAllStringFunc(line, func(s string) string { return `URI="` + absolute(s[5:len(s)-1]) + `"` })
		} else if line != "" {
			line = absolute(line)
		}
		io.WriteString(w, line+"\n")
	}
}
