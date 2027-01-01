//go:build !integrated

package main

import (
	"embed"
	"net/http"
	"path/filepath"
)

const integrated = false

//go:embed web
var assets embed.FS

// Don't inherit Windows file associations for script modules.
var contentTypes = map[string]string{
	".js": "text/javascript; charset=utf-8", ".html": "text/html; charset=utf-8",
	".css": "text/css; charset=utf-8", ".woff2": "font/woff2", ".svg": "image/svg+xml",
}

func serveUI(w http.ResponseWriter, path string) {
	if path == "/" {
		path = "/index.html"
	}
	file, err := assets.ReadFile("web" + path)
	kind := contentTypes[filepath.Ext(path)]
	if err != nil || kind == "" {
		w.WriteHeader(http.StatusNotFound)
		return
	}
	w.Header().Set("Content-Type", kind)
	w.Write(file)
}
