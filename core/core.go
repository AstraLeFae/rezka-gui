// Package core is the gomobile bridge between the Android app and go-hdrezka.
// gomobile only exports simple types, so structured results travel as JSON.
package core

import (
	"encoding/json"
	"errors"
	"fmt"
	"net/url"
	"slices"
	"strings"
	"sync"
	"time"

	hdrezka "github.com/n0madic/go-hdrezka"
	_ "golang.org/x/crypto/x509roots/fallback" // used only if Android's CA store can't be read
)

const (
	probeTimeout   = 12 * time.Second // per mirror: blocked mirrors usually just hang
	requestTimeout = 30 * time.Second
)

// Client is safe for concurrent use after Connect.
type Client struct {
	mu     sync.RWMutex
	site   *hdrezka.HDRezka
	videos map[string]*hdrezka.Video
	direct *Direct
	door   string // entrance of direct for the site library
	media  *media // nil if it could not start: the player then loads by itself
}

func NewClient() *Client {
	d := newDirect()
	c := &Client{videos: map[string]*hdrezka.Video{}, direct: d, door: d.entrance()}
	c.media, _ = startMedia(c.base, d.DialContext)
	return c
}

// SetDirect turns the way past a block by the site's name on or off; see Direct.
func (c *Client) SetDirect(on bool) { c.direct.SetEnabled(on) }

func (c *Client) base() string {
	c.mu.RLock()
	defer c.mu.RUnlock()
	if c.site == nil {
		return ""
	}
	return strings.TrimRight(c.site.URL.String(), "/")
}

func (c *Client) wrap(link string) string {
	if c.media == nil {
		return link
	}
	return c.media.wrap(link)
}

type item struct {
	Title    string `json:"title"`
	URL      string `json:"url"`
	Cover    string `json:"cover"`
	Subtitle string `json:"subtitle"`
	Info     string `json:"info"`
}

type voice struct {
	Index   int    `json:"index"`
	Name    string `json:"name"`
	Premium bool   `json:"premium"`
	Default bool   `json:"default"`
}

type details struct {
	URL           string   `json:"url"`
	Title         string   `json:"title"`
	OriginalTitle string   `json:"original_title"`
	Cover         string   `json:"cover"`
	Description   string   `json:"description"`
	Year          string   `json:"year"`
	Duration      string   `json:"duration"`
	Age           string   `json:"age"`
	Genres        []string `json:"genres"`
	Countries     []string `json:"countries"`
	IMDb          float64  `json:"imdb"`
	Kinopoisk     float64  `json:"kinopoisk"`
	Voices        []voice  `json:"voices"`
}

type season struct {
	Number   int   `json:"number"`
	Episodes []int `json:"episodes"`
}

type quality struct {
	Name string `json:"name"`
	HLS  string `json:"hls"`
	MP4  string `json:"mp4"`
}

type subtitle struct {
	Name string `json:"name"`
	Lang string `json:"lang"`
	URL  string `json:"url"`
}

type playback struct {
	Qualities []quality  `json:"qualities"` // best first
	Subtitles []subtitle `json:"subtitles"`
}

// guard turns a parser panic into an error: an unrecovered Go panic would kill the whole app.
func guard(err *error) {
	if r := recover(); r != nil {
		*err = fmt.Errorf("не удалось разобрать ответ сайта: %v", r)
	}
}

func encode(v any) (string, error) {
	data, err := json.Marshal(v)
	return string(data), err
}

// Connect probes newline-separated HTTPS mirrors in order and returns the active base URL.
func (c *Client) Connect(mirrors string) (base string, err error) {
	defer guard(&err)
	var list []string
	for _, raw := range strings.Fields(mirrors) {
		u, parseErr := url.Parse(raw)
		if parseErr != nil || u.Scheme != "https" || u.Host == "" {
			return "", fmt.Errorf("адрес зеркала должен начинаться с https://: %s", raw)
		}
		list = append(list, raw)
	}
	if len(list) == 0 {
		return "", errors.New("не задано ни одного зеркала")
	}
	site := hdrezka.New().WithAntiBotSolver(true).WithMirrors(list...)
	if c.door != "" && c.direct.on.Load() {
		site.WithProxy(c.door)
	}
	site.Client.Timeout = probeTimeout
	if err := site.Init(); err != nil {
		return "", err
	}
	site.Client.Timeout = requestTimeout
	c.mu.Lock()
	defer c.mu.Unlock()
	c.site = site
	c.videos = map[string]*hdrezka.Video{}
	return site.URL.String(), nil
}

func (c *Client) active() (*hdrezka.HDRezka, error) {
	c.mu.RLock()
	defer c.mu.RUnlock()
	if c.site == nil {
		return nil, errors.New("нет соединения с сайтом")
	}
	return c.site, nil
}

func resolve(site *hdrezka.HDRezka, raw string) string {
	if raw == "" {
		return ""
	}
	u, err := url.Parse(raw)
	if err != nil {
		return ""
	}
	return site.URL.ResolveReference(u).String()
}

func toItems(site *hdrezka.HDRezka, covers []*hdrezka.CoverItem) []item {
	items := make([]item, 0, len(covers))
	for _, cover := range covers {
		if cover.URL == "" || cover.Title == "" {
			continue
		}
		items = append(items, item{
			Title:    strings.TrimSpace(cover.Title),
			URL:      resolve(site, cover.URL),
			Cover:    resolve(site, cover.Cover),
			Subtitle: strings.TrimSpace(cover.Description),
			Info:     strings.TrimSpace(cover.Info),
		})
	}
	return items
}

// Browse returns a JSON array of titles. genre may be empty; filter is last, popular or watching.
func (c *Client) Browse(genre, filter string, limit int) (result string, err error) {
	defer guard(&err)
	site, err := c.active()
	if err != nil {
		return "", err
	}
	covers, err := site.GetCovers(hdrezka.CoverOption{
		Type:   hdrezka.CoverAll,
		Genre:  hdrezka.Genre(genre),
		Filter: hdrezka.Filter(filter),
	}, limit)
	if err != nil {
		return "", err
	}
	return encode(toItems(site, covers))
}

// Search returns a JSON array of titles.
func (c *Client) Search(query string, limit int) (result string, err error) {
	defer guard(&err)
	site, err := c.active()
	if err != nil {
		return "", err
	}
	covers, err := site.Search(query, limit)
	if err != nil {
		return "", err
	}
	return encode(toItems(site, covers))
}

func (c *Client) video(titleURL string) (*hdrezka.HDRezka, *hdrezka.Video, error) {
	c.mu.RLock()
	site, cached := c.site, c.videos[titleURL]
	c.mu.RUnlock()
	if site == nil {
		return nil, nil, errors.New("нет соединения с сайтом")
	}
	if cached != nil {
		return site, cached, nil
	}
	// GetVideo takes the genre from the first path segment and expects an absolute URL.
	u, err := url.Parse(titleURL)
	if err != nil || u.Host == "" || strings.Trim(u.Path, "/") == "" {
		return nil, nil, errors.New("неверная ссылка на тайтл")
	}
	video, err := site.GetVideo(titleURL)
	if err != nil {
		return nil, nil, err
	}
	c.mu.Lock()
	defer c.mu.Unlock()
	if c.site == site {
		if len(c.videos) >= 32 {
			c.videos = map[string]*hdrezka.Video{}
		}
		c.videos[titleURL] = video
	}
	return site, video, nil
}

func voiceName(t *hdrezka.Translation) string {
	if name := strings.TrimSpace(t.Name); name != "" {
		return name
	}
	return "По умолчанию"
}

// Details returns the JSON description of a title together with its voice-overs.
func (c *Client) Details(titleURL string) (result string, err error) {
	defer guard(&err)
	site, video, err := c.video(titleURL)
	if err != nil {
		return "", err
	}
	voices := make([]voice, 0, len(video.Translation))
	for i, t := range video.Translation {
		voices = append(voices, voice{Index: i, Name: voiceName(t), Premium: t.IsPremium, Default: t.IsDefault})
	}
	return encode(details{
		URL:           titleURL,
		Title:         strings.TrimSpace(video.Title),
		OriginalTitle: strings.TrimSpace(video.TitleOriginal),
		Cover:         resolve(site, video.Cover),
		Description:   video.Description,
		Year:          video.Year,
		Duration:      strings.TrimSpace(video.Duration),
		Age:           strings.TrimSpace(video.Age),
		Genres:        append([]string{}, video.Categories...),
		Countries:     append([]string{}, video.Country...),
		IMDb:          video.RatingIMDB.Score,
		Kinopoisk:     video.RatingKinopoisk.Score,
		Voices:        voices,
	})
}

func (c *Client) translation(titleURL string, index int) (*hdrezka.HDRezka, *hdrezka.Video, *hdrezka.Translation, error) {
	site, video, err := c.video(titleURL)
	if err != nil {
		return nil, nil, nil, err
	}
	if index < 0 || index >= len(video.Translation) {
		return nil, nil, nil, errors.New("озвучка не найдена")
	}
	return site, video, video.Translation[index], nil
}

// Episodes returns a JSON array of seasons; it is empty for films.
func (c *Client) Episodes(titleURL string, voiceIndex int) (result string, err error) {
	defer guard(&err)
	_, video, t, err := c.translation(titleURL, voiceIndex)
	if err != nil {
		return "", err
	}
	seasons := []season{}
	if video.Type == hdrezka.Films {
		return encode(seasons)
	}
	episodes, err := t.GetEpisodes()
	if err != nil || len(episodes) == 0 {
		// Cartoons, anime and shows can be single videos: get_episodes rejects
		// them although get_movie works (same rule as the desktop client).
		if video.Type != hdrezka.Series {
			if stream, streamErr := t.GetStream(); streamErr == nil && stream.URL != "" {
				return encode(seasons)
			}
		}
		if err == nil {
			err = errors.New("для этой озвучки серии не найдены")
		}
		return "", err
	}
	for _, number := range episodes.ListSeasons() {
		seasons = append(seasons, season{Number: number, Episodes: episodes.ListEpisodes(number)})
	}
	return encode(seasons)
}

// Stream returns JSON with playable qualities and subtitles. Season 0 means a film.
func (c *Client) Stream(titleURL string, voiceIndex, seasonNumber, episodeNumber int) (result string, err error) {
	defer guard(&err)
	site, _, t, err := c.translation(titleURL, voiceIndex)
	if err != nil {
		return "", err
	}
	var stream *hdrezka.Stream
	if seasonNumber > 0 {
		stream, err = t.GetStream(seasonNumber, episodeNumber)
	} else {
		stream, err = t.GetStream()
	}
	if err != nil {
		return "", err
	}
	out := playback{Qualities: []quality{}, Subtitles: []subtitle{}}
	for _, name := range stream.Qualities() {
		format := stream.Formats[name]
		// Premium qualities play only a short teaser for ordinary accounts.
		if format.IsPremium || (format.HLS == "" && format.MP4 == "") {
			continue
		}
		out.Qualities = append(out.Qualities, quality{Name: name, HLS: c.wrap(format.HLS), MP4: c.wrap(format.MP4)})
	}
	if len(out.Qualities) == 0 {
		return "", errors.New("сайт не вернул доступный поток")
	}
	for name, link := range stream.Subtitles {
		if link == "" {
			continue
		}
		lang, _ := hdrezka.SubtitleLanguageCode(name)
		out.Subtitles = append(out.Subtitles, subtitle{Name: name, Lang: lang, URL: c.wrap(resolve(site, link))})
	}
	slices.SortFunc(out.Subtitles, func(a, b subtitle) int { return strings.Compare(a.Name, b.Name) })
	return encode(out)
}
