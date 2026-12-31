package main

import (
	"encoding/xml"
	"errors"
	"os"
	"path/filepath"
	"strings"
)

var errLogin = errors.New("Cannot change Connect at login. Check your startup settings and installation path.")

type loginEntry interface {
	enabled() (bool, error)
	set(bool) error
}

type startupFile struct {
	path    string
	content string
	marker  string
}

func fileEntry(platform, base, exe string) (startupFile, error) {
	if !filepath.IsAbs(exe) || !filepath.IsAbs(base) || strings.ContainsAny(exe, "\r\n\x00") {
		return startupFile{}, errLogin
	}
	switch platform {
	case "linux":
		// Escape Exec quoting first, then the Desktop Entry string layer.
		quoted := strings.NewReplacer("\\", `\\`, "\"", `\"`, "$", `\$`, "\x60", "\\\x60", "%", "%%").Replace(exe)
		quoted = strings.ReplaceAll(quoted, `\`, `\\`)
		return startupFile{filepath.Join(base, "autostart", "hyprtrack-connect.desktop"),
			"[Desktop Entry]\nType=Application\nName=HyprTrack Connect\nExec=\"" + quoted + "\" serve\nTerminal=false\n",
			"\nName=HyprTrack Connect\n"}, nil
	case "darwin":
		var path strings.Builder
		if err := xml.EscapeText(&path, []byte(exe)); err != nil {
			return startupFile{}, err
		}
		const label = "com.hyprtrack.connect"
		return startupFile{filepath.Join(base, "Library", "LaunchAgents", label+".plist"),
			`<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0"><dict>
<key>Label</key><string>` + label + `</string>
<key>ProgramArguments</key><array><string>` + path.String() + `</string><string>serve</string></array>
<key>RunAtLoad</key><true/>
</dict></plist>
`, "<string>" + label + "</string>"}, nil
	}
	return startupFile{}, errLogin
}

func (s startupFile) read() (string, error) {
	info, err := os.Lstat(s.path)
	if errors.Is(err, os.ErrNotExist) {
		return "", nil
	}
	if err != nil || !info.Mode().IsRegular() || info.Size() > 65536 {
		return "", errLogin
	}
	data, err := os.ReadFile(s.path)
	if err != nil || !strings.Contains(string(data), s.marker) {
		return "", errLogin
	}
	return string(data), nil
}
func (s startupFile) enabled() (bool, error) { value, err := s.read(); return value != "", err }
func (s startupFile) set(on bool) error {
	value, err := s.read()
	if err != nil {
		return err
	}
	if !on {
		if value == "" {
			return nil
		}
		return os.Remove(s.path)
	}
	if value == s.content {
		return nil
	}
	if err := os.MkdirAll(filepath.Dir(s.path), 0700); err != nil {
		return err
	}
	return replaceFile(s.path, []byte(s.content))
}
