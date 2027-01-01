//go:build integrated

package main

import "net/http"

const integrated = true

func serveUI(w http.ResponseWriter, _ string) {
	w.WriteHeader(http.StatusNotFound)
}
