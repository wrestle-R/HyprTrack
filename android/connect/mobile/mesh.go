//go:build mesh

package mobile

import "github.com/wrestle-R/HyprTrack/android/connect/mesh"

func init() { factories["tailscale"] = mesh.Start }
