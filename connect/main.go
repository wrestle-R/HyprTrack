// HyprTrack's opt-in connection service never starts the desktop recorder
// or writes to its database. Desktop builds contain no browser dashboard.
package main

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"io"
	"log"
	"net"
	"net/http"
	"os"
	"os/exec"
	"os/signal"
	"path/filepath"
	"runtime"
	"strconv"
	"syscall"
	"time"

	"github.com/gofrs/flock"
	"github.com/wrestle-R/HyprTrack/android/connect/mobile"
	"github.com/wrestle-R/HyprTrack/connect/reports"
)

const usage = "Usage: hyprtrack-connect [open | serve | enable-login | disable-login]"

var errStart = errors.New("Cannot start HyprTrack Connect. Check your installation and private settings directory.")

// The desktop maps this exit code to a keyring prompt without reading stderr.
const storageExit = 21

func main() {
	log.SetOutput(io.Discard)
	if err := run(os.Args[1:]); err != nil {
		fmt.Fprintln(os.Stderr, err)
		if integrated && errors.Is(err, errStorage) {
			os.Exit(storageExit)
		}
		os.Exit(1)
	}
}

func run(args []string) error {
	action := "open"
	if len(args) > 1 {
		return errors.New(usage)
	}
	if len(args) == 1 {
		action = args[0]
	}
	if action == "--help" || action == "-h" {
		fmt.Println(usage)
		return nil
	}
	if integrated && action == "open" {
		return errors.New("Open Devices in HyprTrack settings to pair a phone.")
	}
	exe, err := os.Executable()
	if err != nil {
		return errStart
	}
	entry, err := loginFor(exe)
	if err != nil {
		return errLogin
	}
	switch action {
	case "enable-login", "disable-login":
		if err := entry.set(action == "enable-login"); err != nil {
			return errLogin
		}
		return nil
	case "open", "serve", "dashboard":
	default:
		return errors.New(usage)
	}
	base, err := os.UserConfigDir()
	if runtime.GOOS == "windows" {
		base = os.Getenv("LOCALAPPDATA")
	}
	if err != nil || !filepath.IsAbs(base) {
		return errStart
	}
	dir := filepath.Join(base, "HyprTrackConnect")
	if os.MkdirAll(dir, 0700) != nil {
		return errStart
	}
	info, err := os.Lstat(dir)
	if err != nil || !info.IsDir() || (runtime.GOOS != "windows" && info.Mode().Perm()&0077 != 0) {
		return errStart
	}
	if action == "open" {
		return launchDashboard(dir, func() error {
			cmd := exec.Command(exe, "dashboard")
			detached(cmd)
			if err := cmd.Start(); err != nil {
				return err
			}
			return cmd.Process.Release()
		}, openBrowser)
	}
	lock := flock.New(filepath.Join(dir, "service.lock"))
	acquired, err := lock.TryLock()
	if err != nil {
		return errStart
	}
	if !acquired {
		return nil
	}
	defer lock.Close()
	ctx, cancel := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer cancel()
	if hook, ok := entry.(interface {
		watchInstaller(string, context.CancelFunc) (func(), error)
	}); ok {
		cleanup, err := hook.watchInstaller(dir, cancel)
		if err != nil {
			return errStart
		}
		defer cleanup()
	}
	return serve(ctx, dir, entry, action == "serve")
}

func launchDashboard(dir string, start func() error, open func(string) error) error {
	code := secret()
	proof := digest(code)
	nonce := digest(secret())
	path := filepath.Join(dir, "open-"+nonce)
	if err := os.WriteFile(path, []byte(proof), 0600); err != nil {
		return errStart
	}
	defer os.Remove(path)
	client := http.Client{Timeout: time.Second, Transport: &http.Transport{DisableKeepAlives: true},
		CheckRedirect: func(*http.Request, []*http.Request) error { return http.ErrUseLastResponse }}
	deadline := time.Now().Add(30 * time.Second)
	started := false
	for time.Now().Before(deadline) {
		b, err := os.ReadFile(filepath.Join(dir, "port"))
		if port, parseErr := strconv.ParseUint(string(b), 10, 16); err == nil && parseErr == nil && port > 0 {
			base := "http://127.0.0.1:" + strconv.Itoa(int(port))
			req, _ := http.NewRequest(http.MethodPost, base+"/launch", nil)
			req.Header.Set("X-Connect-Launch", nonce)
			if response, err := client.Do(req); err == nil {
				result, err := io.ReadAll(io.LimitReader(response.Body, 65))
				response.Body.Close()
				if err == nil && response.StatusCode == 200 && string(result) == proof {
					if open(base+"/#"+code) != nil {
						return errors.New("Cannot open the default browser. Check your browser settings and reopen Connect.")
					}
					return nil
				}
			}
		}
		if !started {
			if err := start(); err != nil {
				return errStart
			}
			started = true
		}
		time.Sleep(100 * time.Millisecond)
	}
	return errStart
}

func localReport(ctx context.Context, request string) string {
	path, err := reports.DatabasePath()
	if err != nil {
		return problem("Desktop history unavailable.")
	}
	return reports.QueryContext(ctx, path, request)
}

func (d *dashboard) inactive() bool {
	if d.host.failed.Load() {
		return true
	}
	var state struct{ Mode string }
	return json.Unmarshal([]byte(d.node.Command(`{"op":"status"}`)), &state) != nil || state.Mode == "" || state.Mode == "off"
}

func serve(ctx context.Context, dir string, login loginEntry, atLogin bool) error {
	v := &vault{path: filepath.Join(dir, "devices.enc"), keys: systemKeys{}}
	data, loadErr := v.load()
	// The native Devices panel can retry by launching a fresh process. A
	// listener started with a failed vault would keep returning the old
	// error even after the user unlocked their keyring.
	if loadErr != nil && (integrated || atLogin) {
		return loadErr
	}
	if atLogin && len(data) == 0 {
		return nil
	}
	listener, err := net.Listen("tcp4", "127.0.0.1:0")
	if err != nil {
		return errStart
	}
	defer listener.Close()
	d := newDashboard(dir, listener.Addr().String())
	d.name, _ = os.Hostname()
	if d.name == "" || len(d.name) > 96 {
		d.name = "Desktop"
	}
	d.login = login
	d.prepare = func() error { return v.unlock(true) }
	d.host = &desktopHost{initial: data, save: v.store, query: localReport, changed: d.changed, stop: make(chan struct{})}
	if loadErr != nil {
		// Do not create a new identity after a keyring, I/O or decryption error.
		d.host.failed.Store(true)
	} else {
		d.node = mobile.New(d.host, d.name, true)
		defer d.node.Close()
	}
	if loadErr == nil && integrated {
		// Also adopt opted-in settings from the older desktop tool.
		_ = resumeHint(dir, !d.inactive())
	}
	if atLogin && d.inactive() {
		return nil
	}
	return d.listen(ctx, listener)
}

func (d *dashboard) listen(ctx context.Context, listener net.Listener) error {
	_, port, _ := net.SplitHostPort(d.address)
	path := filepath.Join(d.dir, "port")
	if replaceFile(path, []byte(port)) != nil {
		return errStart
	}
	defer os.Remove(path)
	srv := http.Server{Handler: d, ReadHeaderTimeout: 4 * time.Second, ReadTimeout: 8 * time.Second,
		WriteTimeout: 40 * time.Second, IdleTimeout: 45 * time.Second, MaxHeaderBytes: 8192, ErrorLog: log.New(io.Discard, "", 0)}
	defer srv.Close()
	stopped := make(chan error, 1)
	go func() { stopped <- srv.Serve(listener) }()
	// With Connect off only the setup page remains, until its last tab closes.
	idle := time.NewTicker(time.Minute)
	defer idle.Stop()
	failed := d.host.stop
	for {
		select {
		case <-failed:
			failed = nil
			d.node.Close()
			d.changed()
		case <-ctx.Done():
			return nil
		case <-stopped:
			return errStart
		case <-idle.C:
			d.mu.Lock()
			expired := time.Since(d.activity) > 2*time.Minute
			d.mu.Unlock()
			if expired && d.inactive() {
				return nil
			}
		}
	}
}
