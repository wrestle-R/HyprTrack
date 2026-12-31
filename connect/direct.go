//go:build direct

package main

import "github.com/wrestle-R/HyprTrack-Android/connect/direct"

func hasDirect() bool { return direct.SignalURL != "" }
