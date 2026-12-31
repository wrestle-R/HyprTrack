//go:build direct

package main

import "github.com/wrestle-R/HyprTrack/android/connect/direct"

func hasDirect() bool { return direct.SignalURL != "" }
