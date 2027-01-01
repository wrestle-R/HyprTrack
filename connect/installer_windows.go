package main

import (
	"context"
	"os"
	"path/filepath"
	"strconv"

	"golang.org/x/sys/windows"
)

// watchInstaller runs only while this process owns service.lock. NSIS checks the
// process image against its install path before signaling the session-local event.
func (startupCommand) watchInstaller(dir string, cancel context.CancelFunc) (func(), error) {
	pid := strconv.Itoa(os.Getpid())
	name, err := windows.UTF16PtrFromString(`Local\HyprTrack.Connect.Stop.` + pid)
	if err != nil {
		return nil, err
	}
	event, err := windows.CreateEvent(nil, 1, 0, name)
	if err != nil {
		if event != 0 { // ERROR_ALREADY_EXISTS returns an open handle.
			windows.CloseHandle(event)
		}
		return nil, err
	}
	path := filepath.Join(dir, "service.pid")
	if err := replaceFile(path, []byte(pid)); err != nil {
		windows.CloseHandle(event)
		return nil, err
	}

	done := make(chan struct{})
	go func() {
		defer close(done)
		if status, err := windows.WaitForSingleObject(event, windows.INFINITE); err == nil && status == windows.WAIT_OBJECT_0 {
			cancel()
		}
	}()
	return func() {
		os.Remove(path)
		// Wake the waiter on ordinary idle exit too, before closing its handle.
		windows.SetEvent(event)
		<-done
		windows.CloseHandle(event)
	}, nil
}
