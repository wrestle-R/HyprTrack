//go:build direct

package mobile

import "github.com/wrestle-R/HyprTrack-Android/connect/direct"

func init() { factories["direct"] = direct.Start }
