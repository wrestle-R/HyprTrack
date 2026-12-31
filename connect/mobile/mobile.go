// Package mobile exposes a narrow gomobile-compatible API. Call Command
// off the UI thread. Pair waits for confirmation on the desktop.
package mobile

import "github.com/wrestle-R/HyprTrack-Android/connect/engine"

// Host must keep Load/Save bytes in native secure storage, excluded from
// backup. Only expose read-only analytics through Query. Changed is a
// notification to refresh status and drop data for disconnected devices.
type Host interface {
	Load() []byte
	Save(data []byte)
	Query(request string) string
	Changed()
}

type Node struct{ core *engine.Node }

var factories = map[string]engine.Factory{}

func New(host Host, name string, desktop bool) *Node {
	return &Node{engine.New(host, name, desktop, factories)}
}

func (n *Node) Command(request string) string { return n.core.Command(request) }
func (n *Node) Close()                        { n.core.Close() }

// Open is the Java/Kotlin-friendly spelling of New.
func Open(host Host, name string, desktop bool) *Node { return New(host, name, desktop) }
