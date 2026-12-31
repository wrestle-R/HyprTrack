package mesh

// Android app UIDs cannot enumerate interfaces using NETLINK_ROUTE. Enable
// Tailscale's own fallback, which asks UDP sockets for the default source
// addresses without sending packets. tsnet doesn't include it by default.
import _ "tailscale.com/feature/androidbin"
