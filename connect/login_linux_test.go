package main

import (
	"context"
	"os"
	"os/exec"
	"path/filepath"
	"testing"
	"time"
)

// Go string comparisons miss a subtle difference between a valid desktop
// file and a launcher that actually starts the intended program.
func TestLoginThroughGIO(t *testing.T) {
	for _, tool := range []string{"desktop-file-validate", "gio"} {
		if _, err := exec.LookPath(tool); err != nil {
			if os.Getenv("GITHUB_ACTIONS") == "true" {
				t.Fatal(err)
			}
			t.Skipf("%s is needed to check desktop entries", tool)
		}
	}
	for _, name := range []string{"Desktop tools", "HyprTrack 100% local", "version=2", `A "quoted" folder %U $HOME & %f`} {
		t.Run(name, func(t *testing.T) {
			home := t.TempDir()
			exe := filepath.Join(home, name, "hyprtrack-connect")
			if err := os.Mkdir(filepath.Dir(exe), 0700); err != nil {
				t.Fatal(err)
			}
			script := "#!/bin/sh\nprintf '%s\\n' \"$0\" \"$@\" > \"$HOME/received\"\n"
			if err := os.WriteFile(exe, []byte(script), 0700); err != nil {
				t.Fatal(err)
			}
			entry, err := fileEntry("linux", home, exe)
			if err != nil {
				t.Fatal(err)
			}
			if err := entry.set(true); err != nil {
				t.Fatal(err)
			}
			ctx, cancel := context.WithTimeout(t.Context(), 5*time.Second)
			defer cancel()
			for _, argv := range [][]string{{"desktop-file-validate", entry.path}, {"gio", "launch", entry.path}} {
				cmd := exec.CommandContext(ctx, argv[0], argv[1:]...)
				cmd.Env = []string{"HOME=" + home, "XDG_CONFIG_HOME=" + home, "XDG_DATA_HOME=" + home,
					"XDG_RUNTIME_DIR=" + home, "GIO_USE_VFS=local", "LANG=C.UTF-8", "PATH=/usr/bin:/bin"}
				if log, err := cmd.CombinedOutput(); err != nil {
					t.Fatalf("%s: %v, %s", argv[0], err, log)
				}
			}
			// A launcher may return before its child writes the marker.
			for {
				got, _ := os.ReadFile(filepath.Join(home, "received"))
				if string(got) == exe+"\nserve\n" {
					return
				}
				select {
				case <-ctx.Done():
					t.Fatalf("unexpected login arguments: %q", got)
				case <-time.After(10 * time.Millisecond):
				}
			}
		})
	}
}
