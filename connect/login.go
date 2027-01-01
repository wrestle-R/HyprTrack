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

func desktopArg(arg string) string {
	// Escape Exec quoting first, then the Desktop Entry string layer.
	quoted := strings.NewReplacer("\\", `\\`, "\"", `\"`, "$", `\$`, "\x60", "\\\x60", "%", "%%").Replace(arg)
	return `"` + strings.ReplaceAll(quoted, `\`, `\\`) + `"`
}

func fileEntry(platform, base, exe string) (startupFile, error) {
	return startupEntry(platform, base, exe, "serve")
}

func startupEntry(platform, base, exe, action string) (startupFile, error) {
	if !filepath.IsAbs(exe) || !filepath.IsAbs(base) || strings.ContainsAny(exe, "\r\n\x00") {
		return startupFile{}, errLogin
	}
	switch platform {
	case "linux":
		command := desktopArg(exe) + " " + action
		if strings.ContainsAny(exe, "%=") {
			// GIO looks up argv[0] before expanding %% and the desktop
			// entry spec forbids '=' there. Pass the path as an argument
			// to a constant command. Never interpolate it into shell code.
			command = "/bin/sh -c " + desktopArg(`exec "$@"`) + " hyprtrack-connect " + command
		}
		return startupFile{filepath.Join(base, "autostart", "hyprtrack-connect.desktop"),
			"[Desktop Entry]\nType=Application\nName=HyprTrack Connect\nExec=" + command + "\nTerminal=false\n",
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
