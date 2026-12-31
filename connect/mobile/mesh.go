//go:build mesh

package mobile

import "github.com/wrestle-R/HyprTrack-Android/connect/mesh"

func init() { factories["tailscale"] = mesh.Start }
