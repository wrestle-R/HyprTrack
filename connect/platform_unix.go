//go:build linux || darwin

package main

import (
	"os"
	"os/exec"
	"path/filepath"
	"runtime"
	"syscall"
	"time"
)

func loginFor(exe string) (loginEntry, error) {
	var base string
	var err error
	if runtime.GOOS == "darwin" {
		base, err = os.UserHomeDir()
	} else {
		base, err = os.UserConfigDir()
	}
	if err != nil {
		return nil, err
	}
	if integrated && runtime.GOOS == "linux" {
		// Temporary AppImage mounts are gone at the next login. Use the
		// persistent image and run only the connection engine from it.
		if image := os.Getenv("APPIMAGE"); image != "" {
			root := os.Getenv("APPDIR")
			if !filepath.IsAbs(root) || filepath.Join(root, "usr/bin/hyprtrack-connect") != exe {
				return nil, errLogin
			}
			return startupEntry("linux", base, image, "--connect-login")
		}
	}
	return fileEntry(runtime.GOOS, base, exe)
}
func detached(cmd *exec.Cmd) { cmd.SysProcAttr = &syscall.SysProcAttr{Setsid: true} }
func openBrowser(url string) error {
	opener := "xdg-open"
	if runtime.GOOS == "darwin" {
		opener = "/usr/bin/open"
	}
	cmd := exec.Command(opener, url)
	if err := cmd.Start(); err != nil {
		return err
	}
	// Report fast opener failures. Some xdg-open implementations wait for
	// the browser itself, so never block Settings on the browser lifetime.
	done := make(chan error, 1)
	go func() { done <- cmd.Wait() }()
	select {
	case err := <-done:
		return err
	case <-time.After(2 * time.Second):
		return nil
	}
}
