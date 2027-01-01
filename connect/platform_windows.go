package main

import (
	"errors"
	"os/exec"
	"strings"
	"syscall"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/registry"
)

const runKey = `Software\Microsoft\Windows\CurrentVersion\Run`
const runName = "HyprTrack Connect"

type startupCommand string

func loginFor(exe string) (loginEntry, error) {
	if strings.ContainsAny(exe, "\r\n\"") {
		return nil, errLogin
	}
	return startupCommand(`"` + exe + `" serve`), nil
}
func (s startupCommand) read() (string, error) {
	k, err := registry.OpenKey(registry.CURRENT_USER, runKey, registry.QUERY_VALUE)
	if errors.Is(err, registry.ErrNotExist) {
		return "", nil
	}
	if err != nil {
		return "", err
	}
	defer k.Close()
	value, kind, err := k.GetStringValue(runName)
	if errors.Is(err, registry.ErrNotExist) {
		return "", nil
	}
	// A standalone installation may still own the user's startup setting.
	if err != nil || kind != registry.SZ || !strings.EqualFold(value, string(s)) {
		return "", errLogin
	}
	return value, nil
}
func (s startupCommand) enabled() (bool, error) { value, err := s.read(); return value != "", err }
func (s startupCommand) set(on bool) error {
	value, err := s.read()
	if err != nil {
		return err
	}
	if on == (value != "") {
		return nil
	}
	k, _, err := registry.CreateKey(registry.CURRENT_USER, runKey, registry.SET_VALUE)
	if err != nil {
		return err
	}
	defer k.Close()
	if !on {
		return k.DeleteValue(runName)
	}
	return k.SetStringValue(runName, string(s))
}
func detached(cmd *exec.Cmd) {
	cmd.SysProcAttr = &syscall.SysProcAttr{CreationFlags: windows.CREATE_NEW_PROCESS_GROUP | windows.DETACHED_PROCESS}
}
func openBrowser(url string) error {
	u, err := windows.UTF16PtrFromString(url)
	if err != nil {
		return err
	}
	return windows.ShellExecute(0, nil, u, nil, nil, windows.SW_SHOWNORMAL)
}
