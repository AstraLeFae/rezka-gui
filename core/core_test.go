package core

import (
	"encoding/json"
	"encoding/pem"
	"fmt"
	"net/http"
	"net/http/httptest"
	"os"
	"path/filepath"
	"strings"
	"testing"
)

const listing = `<html><head><title>x</title></head><body><div class="b-content__inline_items">
<div class="b-content__inline_item"><div class="b-content__inline_item-cover"><a href="/series/1-a.html"><img src="/i/a.jpg"></a><span class="info">2 сезон</span></div>
<div class="b-content__inline_item-link"><a href="/series/1-a.html">Сериал</a><div>2024, США</div></div></div></div></body></html>`

func page(id string) string {
	return `<html><head><title>x</title></head><body><h1 itemprop="name">Тайтл</h1>
<input type="hidden" id="post_id" value="` + id + `"><div data-id="` + id + `" id="send-video-issue"></div>
<ul><li class="b-translator__item" data-translator_id="7">Дубляж</li>
<li class="b-translator__item b-prem_translator" data-translator_id="8">Премиум</li></ul>
<a data-imagelightbox="cover" href="/i/big.jpg"></a></body></html>`
}

var server *httptest.Server

func TestMain(m *testing.M) {
	mux := http.NewServeMux()
	mux.HandleFunc("/", func(w http.ResponseWriter, r *http.Request) { fmt.Fprint(w, listing) })
	mux.HandleFunc("/series/", func(w http.ResponseWriter, r *http.Request) { fmt.Fprint(w, page("1")) })
	mux.HandleFunc("/films/", func(w http.ResponseWriter, r *http.Request) { fmt.Fprint(w, page("2")) })
	mux.HandleFunc("/animation/", func(w http.ResponseWriter, r *http.Request) { fmt.Fprint(w, page("3")) })
	mux.HandleFunc("/ajax/get_cdn_series/", func(w http.ResponseWriter, r *http.Request) {
		r.ParseForm()
		var out map[string]any
		switch r.Form.Get("action") {
		case "get_episodes":
			if r.Form.Get("id") != "1" {
				out = map[string]any{"success": false, "message": "нет серий"}
				break
			}
			out = map[string]any{"success": true, "episodes": `<ul class="b-simple_episodes__list">
<li class="b-simple_episode__item" data-season_id="1" data-episode_id="2"></li>
<li class="b-simple_episode__item" data-season_id="1" data-episode_id="1"></li></ul>`}
		default:
			name := r.Form.Get("action") + r.Form.Get("season") + "-" + r.Form.Get("episode")
			out = map[string]any{"success": true,
				"url": "[720p]https://c/" + name + "-720.mp4:hls:manifest.m3u8 or https://c/" + name + "-720.mp4," +
					"[1080p]https://c/" + name + "-1080.mp4:hls:manifest.m3u8 or https://c/" + name + "-1080.mp4",
				"subtitle": "[Русский]https://c/ru.vtt,[English]https://c/en.vtt"}
		}
		json.NewEncoder(w).Encode(out)
	})
	server = httptest.NewTLSServer(mux)
	dir, err := os.MkdirTemp("", "core")
	if err != nil {
		panic(err)
	}
	cert := filepath.Join(dir, "ca.pem")
	os.WriteFile(cert, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: server.Certificate().Raw}), 0o600)
	os.Setenv("SSL_CERT_FILE", cert)
	code := m.Run()
	server.Close()
	os.RemoveAll(dir)
	os.Exit(code)
}

func connected(t *testing.T) *Client {
	t.Helper()
	c := NewClient()
	if _, err := c.Connect(server.URL); err != nil {
		t.Fatal(err)
	}
	return c
}

func decode[T any](t *testing.T, raw string, err error) T {
	t.Helper()
	if err != nil {
		t.Fatal(err)
	}
	var v T
	if err := json.Unmarshal([]byte(raw), &v); err != nil {
		t.Fatal(err)
	}
	return v
}

func TestSearchResolvesRelativeLinks(t *testing.T) {
	c := connected(t)
	raw, err := c.Search("a", 20)
	items := decode[[]item](t, raw, err)
	if len(items) != 1 || items[0].URL != server.URL+"/series/1-a.html" || items[0].Cover != server.URL+"/i/a.jpg" {
		t.Fatalf("unexpected items: %+v", items)
	}
}

func TestSeriesFlow(t *testing.T) {
	c := connected(t)
	link := server.URL + "/series/1-a.html"
	raw, err := c.Details(link)
	d := decode[details](t, raw, err)
	if d.Title != "Тайтл" || len(d.Voices) != 2 || !d.Voices[1].Premium || d.Cover != server.URL+"/i/big.jpg" {
		t.Fatalf("unexpected details: %+v", d)
	}
	raw, err = c.Episodes(link, 0)
	s := decode[[]season](t, raw, err)
	if len(s) != 1 || fmt.Sprint(s[0].Episodes) != "[1 2]" {
		t.Fatalf("unexpected seasons: %+v", s)
	}
	raw, err = c.Stream(link, 0, 1, 2)
	p := decode[playback](t, raw, err)
	if len(p.Qualities) != 2 || p.Qualities[0].Name != "1080p" || p.Qualities[0].MP4 != "https://c/get_stream1-2-1080.mp4" {
		t.Fatalf("unexpected qualities: %+v", p.Qualities)
	}
	if len(p.Subtitles) != 2 || p.Subtitles[0].Name != "English" {
		t.Fatalf("unexpected subtitles: %+v", p.Subtitles)
	}
}

func TestStandaloneVideosHaveNoEpisodes(t *testing.T) {
	c := connected(t)
	for _, path := range []string{"/films/2-b.html", "/animation/3-c.html"} {
		raw, err := c.Episodes(server.URL+path, 0)
		if s := decode[[]season](t, raw, err); len(s) != 0 {
			t.Fatalf("%s: %+v", path, s)
		}
		raw, err = c.Stream(server.URL+path, 0, 0, 0)
		if p := decode[playback](t, raw, err); !strings.Contains(p.Qualities[0].HLS, "get_movie") {
			t.Fatalf("%s: %+v", path, p)
		}
	}
}

func TestBadInputReturnsErrors(t *testing.T) {
	c := NewClient()
	if _, err := c.Search("x", 1); err == nil {
		t.Fatal("search must fail before Connect")
	}
	if _, err := c.Connect("http://insecure.example"); err == nil {
		t.Fatal("plain http must be rejected")
	}
	c = connected(t)
	if _, err := c.Details("/films/2-b.html"); err == nil {
		t.Fatal("relative URL must be rejected")
	}
	if _, err := c.Stream(server.URL+"/films/2-b.html", 9, 0, 0); err == nil {
		t.Fatal("unknown voice must be rejected")
	}
}
