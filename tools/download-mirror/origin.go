// The overseas origin fetches only the public upstreams used by MC Mobile Server.
package main

import (
	"bytes"
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"net/url"
	"path"
	"regexp"
	"strings"
	"time"
)

const prefix = "/mc-mirror/v1/"
const userAgent = "MC-Mobile-Server/download-mirror (https://github.com/braze-taffo/MCmobileserver)"
const maxMetadata = 8 << 20
const maxFile = 1 << 30

type rule struct {
	path  *regexp.Regexp
	asset bool
}

func ruleFor(pattern string, asset bool) rule {
	return rule{regexp.MustCompile("^" + pattern + "$"), asset}
}

var rules = map[string][]rule{
	"piston-meta.mojang.com": {
		ruleFor(`/mc/game/version_manifest_v2\.json|/v1/packages/[a-f0-9]{40}/[^/]+\.json`, false),
	},
	"launchermeta.mojang.com": {
		ruleFor(`/mc/game/version_manifest(?:_v2)?\.json|/v1/packages/[a-f0-9]{40}/[^/]+\.json`, false),
	},
	"piston-data.mojang.com": {ruleFor(`/v1/objects/[a-f0-9]{40}/server\.jar`, true)},
	"launcher.mojang.com":    {ruleFor(`/v1/objects/[a-f0-9]{40}/server\.jar`, true)},
	"fill.papermc.io": {
		ruleFor(`/v3/projects/(?:paper|folia)(?:/versions/[0-9.]+/builds/latest)?`, false),
	},
	"fill-data.papermc.io": {ruleFor(`/v1/objects/[a-f0-9]{64}/(?:paper|folia)-[^/]+\.jar`, true)},
	"api.purpurmc.org": {
		ruleFor(`/v2/purpur(?:/[0-9.]+/latest)?`, false),
		ruleFor(`/v2/purpur/[0-9.]+/[0-9]+/download`, true),
	},
	"meta.fabricmc.net": {
		ruleFor(`/v2/versions/(?:game|loader|installer)`, false),
		ruleFor(`/v2/versions/loader/[\w.+-]+/[\w.+-]+/[\w.+-]+/server/jar`, true),
	},
	"files.minecraftforge.net": {ruleFor(`/net/minecraftforge/forge/promotions_slim\.json`, false)},
	"maven.minecraftforge.net": {
		ruleFor(`/net/minecraftforge/forge/promotions_slim\.json`, false),
		ruleFor(`/net/minecraftforge/forge/[^/]+/forge-[^/]+-installer\.jar`, true),
	},
	"maven.neoforged.net": {
		ruleFor(`/api/maven/versions/releases/net/neoforged/neoforge`, false),
		ruleFor(`/releases/net/neoforged/neoforge/[^/]+/neoforge-[^/]+-installer\.jar`, true),
	},
	"api.modrinth.com": {
		ruleFor(`/v2/(?:search|project/[\w-]+(?:/version)?|version/[\w-]+|version_file/[a-f0-9]{128})`, false),
	},
	"cdn.modrinth.com": {ruleFor(`/data/[a-zA-Z0-9]+/versions/[a-zA-Z0-9]+/[^/]+\.(?i:jar)`, true)},
	"github.com": {
		ruleFor(`/AngelAuraMC/angelauramc-openjdk-build/releases/download/download_jre(?:8|17)/jre(?:8|17)-android-(?:arm64|x86_64)\.tar\.xz`, true),
	},
}

func upstreamURL(in *url.URL) (*url.URL, bool) {
	if !strings.HasPrefix(in.Path, prefix) || len(in.RawQuery) > 4096 {
		return nil, false
	}
	host, tail, ok := strings.Cut(strings.TrimPrefix(in.Path, prefix), "/")
	if !ok || path.Clean("/"+tail) != "/"+tail ||
		strings.ContainsAny(tail, "\\\x00\r\n") ||
		strings.Contains(strings.ToLower(in.EscapedPath()), "%2f") {
		return nil, false
	}
	if in.RawQuery != "" && host != "api.modrinth.com" {
		return nil, false
	}
	for _, rule := range rules[host] {
		if rule.path.MatchString("/" + tail) {
			return &url.URL{Scheme: "https", Host: host, Path: "/" + tail, RawQuery: in.RawQuery}, rule.asset
		}
	}
	return nil, false
}

func checkRedirect(next *http.Request, via []*http.Request) error {
	u := next.URL
	if len(via) >= 5 || u.Scheme != "https" || u.User != nil || u.Port() != "" {
		return errors.New("upstream redirect rejected")
	}
	first := via[0].URL.Host
	if first == "github.com" && (u.Host == "release-assets.githubusercontent.com" ||
		u.Host == "objects.githubusercontent.com") && strings.HasPrefix(u.Path, "/github-production-release-asset") {
		return nil
	}
	if u.Host == first || (first == "files.minecraftforge.net" && u.Host == "maven.minecraftforge.net") {
		allowed, _ := upstreamURL(&url.URL{Path: prefix + u.Host + u.Path, RawQuery: u.RawQuery})
		if allowed != nil {
			return nil
		}
	}
	return errors.New("upstream redirect rejected")
}

var upstream = &http.Client{
	Transport: &http.Transport{
		DialContext:       (&net.Dialer{Timeout: 8 * time.Second, KeepAlive: 30 * time.Second}).DialContext,
		ForceAttemptHTTP2: true, MaxIdleConns: 64, MaxIdleConnsPerHost: 8,
		TLSHandshakeTimeout: 8 * time.Second, ResponseHeaderTimeout: 20 * time.Second,
		IdleConnTimeout: 90 * time.Second, DisableCompression: true,
	},
	CheckRedirect: checkRedirect,
}

func serve(w http.ResponseWriter, r *http.Request) {
	if r.Method != http.MethodGet && r.Method != http.MethodHead {
		w.Header().Set("Allow", "GET, HEAD")
		http.Error(w, "method not allowed", http.StatusMethodNotAllowed)
		return
	}
	target, asset := upstreamURL(r.URL)
	if target == nil {
		http.NotFound(w, r)
		return
	}
	deadline := 25 * time.Second
	if asset {
		deadline = 8 * time.Minute
	}
	ctx, cancel := context.WithTimeout(r.Context(), deadline)
	defer cancel()
	req, err := http.NewRequestWithContext(ctx, r.Method, target.String(), nil)
	if err != nil {
		http.Error(w, "bad request", http.StatusBadRequest)
		return
	}
	req.Header.Set("User-Agent", userAgent)
	resp, err := upstream.Do(req)
	if err != nil {
		log.Printf("%s: upstream request failed (%T)", target.Host, err)
		http.Error(w, "upstream unavailable", http.StatusBadGateway)
		return
	}
	defer resp.Body.Close()
	if resp.StatusCode == http.StatusNotFound {
		http.NotFound(w, r)
		return
	}
	if resp.StatusCode != http.StatusOK {
		log.Printf("%s: upstream HTTP %d", target.Host, resp.StatusCode)
		http.Error(w, "upstream unavailable", http.StatusBadGateway)
		return
	}
	if asset {
		serveFile(w, r, resp)
		return
	}
	w.Header().Set("Content-Type", "application/json")
	if r.Method == http.MethodHead {
		return
	}
	body, err := io.ReadAll(io.LimitReader(resp.Body, maxMetadata+1))
	if err != nil || len(body) > maxMetadata || !json.Valid(body) {
		http.Error(w, "invalid upstream metadata", http.StatusBadGateway)
		return
	}
	w.Header().Set("Cache-Control", "public, max-age=120")
	w.Header().Set("Content-Length", fmt.Sprint(len(body)))
	_, _ = io.Copy(w, bytes.NewReader(body))
}

func serveFile(w http.ResponseWriter, r *http.Request, resp *http.Response) {
	typ := strings.ToLower(resp.Header.Get("Content-Type"))
	if strings.HasPrefix(typ, "text/") || strings.Contains(typ, "json") ||
		resp.ContentLength > maxFile || resp.ContentLength == 0 {
		http.Error(w, "invalid upstream file", http.StatusBadGateway)
		return
	}
	if resp.ContentLength > 0 {
		w.Header().Set("Content-Length", fmt.Sprint(resp.ContentLength))
	}
	for _, name := range []string{"ETag", "Last-Modified"} {
		if value := resp.Header.Get(name); value != "" {
			w.Header().Set(name, value)
		}
	}
	w.Header().Set("Content-Type", "application/octet-stream")
	w.Header().Set("Cache-Control", "public, max-age=604800")
	w.WriteHeader(http.StatusOK)
	if r.Method != http.MethodHead {
		n, err := io.Copy(w, io.LimitReader(resp.Body, maxFile+1))
		if err != nil || n > maxFile || (resp.ContentLength > 0 && resp.ContentLength != n) || n == 0 {
			panic(http.ErrAbortHandler) // A partial response must never populate the edge cache.
		}
	}
}

func main() {
	server := &http.Server{
		Addr: "127.0.0.1:18491", Handler: http.HandlerFunc(serve),
		ReadHeaderTimeout: 5 * time.Second, IdleTimeout: 30 * time.Second,
		MaxHeaderBytes: 16 << 10,
	}
	log.Fatal(server.ListenAndServe())
}
