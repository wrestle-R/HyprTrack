package engine

import (
	"context"
	"crypto/tls"
	"encoding/json"
	"errors"
	"sync"
	"sync/atomic"
	"time"
	"unicode/utf8"
)

const maxInflight = 8
const heartbeat = 45 * time.Second

type flight struct {
	request, result string
	waiters         int
	done            chan struct{}
}

// One reader and one bounded writer serve both directions. There is no
// result cache. At most maxInflight requests and responses can queue.
type link struct {
	node        *Node
	peer, route string
	ctx         context.Context
	cancel      context.CancelFunc
	conn        *tls.Conn
	out         chan frame
	latency     atomic.Int64
	queuedBytes atomic.Int64
	mu          sync.Mutex
	next        uint32
	sent        map[uint32]*flight
	received    map[uint32]context.CancelFunc
	probe       time.Time
	advertised  Addresses
}

func newLink(n *Node, r *run, c *tls.Conn, id, route string) *link {
	ctx, cancel := context.WithCancel(r)
	return &link{node: n, peer: id, route: route, ctx: ctx, cancel: cancel, conn: c, out: make(chan frame, 2*maxInflight+4),
		sent: make(map[uint32]*flight), received: make(map[uint32]context.CancelFunc)}
}

func (l *link) close() {
	l.cancel()
	// Do not block a mode change on close_notify to an unreachable peer.
	l.conn.NetConn().Close()
}

func (l *link) send(f frame) bool {
	// Bound queued data as well as the number of calls on slow links.
	if f.kind == response && l.queuedBytes.Add(int64(len(f.body))) > 2*maxReply {
		l.queuedBytes.Add(-int64(len(f.body)))
		f.body = []byte(`{"error":"device busy"}`)
		l.queuedBytes.Add(int64(len(f.body)))
	}
	select {
	case <-l.ctx.Done():
		return false
	case l.out <- f:
		return true
	default:
		l.close()
		return false
	}
}

func (l *link) writer() {
	defer l.close()
	ticker := time.NewTicker(heartbeat)
	defer ticker.Stop()
	var fw frameWriter
	var heartbeats uint
	for {
		var f frame
		select {
		case <-l.ctx.Done():
			return
		case f = <-l.out:
		case <-ticker.C:
			l.mu.Lock()
			if !l.probe.IsZero() {
				l.mu.Unlock()
				return
			}
			l.probe = time.Now()
			heartbeats++
			if l.route != "local" && !l.node.desktop && heartbeats%2 == 0 && len(l.sent) == 0 && len(l.received) == 0 {
				go l.node.preferLocal(l)
			}
			l.mu.Unlock()
			f = frame{kind: ping}
		}
		l.conn.SetWriteDeadline(time.Now().Add(15 * time.Second))
		if fw.write(l.conn, f) != nil {
			return
		}
		if f.kind == response {
			l.queuedBytes.Add(-int64(len(f.body)))
		}
	}
}

func (l *link) serve() {
	go l.writer()
	defer func() {
		l.close()
		n := l.node
		n.mu.Lock()
		if n.links[l.peer] == l {
			delete(n.links, l.peer)
			n.reconnectLocked(l.peer)
			n.changed()
		}
		n.mu.Unlock()
	}()
	for {
		l.conn.SetReadDeadline(time.Now().Add(2*heartbeat + 5*time.Second))
		f, err := readFrame(l.conn, 0)
		if err != nil || l.ctx.Err() != nil {
			return
		}
		switch f.kind {
		case request:
			if !l.dispatch(f) {
				return
			}
		case cancelCall:
			l.mu.Lock()
			if stop := l.received[f.id]; stop != nil {
				stop()
			}
			l.mu.Unlock()
		case response:
			if !utf8.Valid(f.body) || !json.Valid(f.body) {
				return
			}
			l.mu.Lock()
			if q := l.sent[f.id]; q != nil {
				delete(l.sent, f.id)
				q.result = string(f.body)
				close(q.done)
			}
			l.mu.Unlock()
		case ping:
			l.send(frame{kind: pong, id: f.id})
		case pong:
			l.mu.Lock()
			if !l.probe.IsZero() {
				l.latency.Store(max(1, time.Since(l.probe).Milliseconds()))
				l.probe = time.Time{}
				l.node.changed()
			}
			l.mu.Unlock()
		case addressUpdate:
			var a Addresses
			if l.node.desktop || !decode(f.body, &a) || !a.valid() {
				return
			}
			l.node.remember(l, a)
		default:
			return
		}
	}
}

// Identical simultaneous calls share one request. Only the last waiter
// canceling tells the source to abandon the query.
func (l *link) call(ctx context.Context, req string) (string, error) {
	l.mu.Lock()
	var id uint32
	var q *flight
	for key, v := range l.sent {
		if v.request == req {
			id, q = key, v
			break
		}
	}
	if q == nil {
		if len(l.sent) >= maxInflight {
			l.mu.Unlock()
			return "", errors.New("too many simultaneous requests")
		}
		l.next++
		id = l.next
		q = &flight{request: req, done: make(chan struct{})}
		l.sent[id] = q
		l.send(frame{request, id, []byte(req)})
	}
	q.waiters++
	l.mu.Unlock()
	select {
	case <-q.done:
		return q.result, nil
	case <-ctx.Done():
		l.mu.Lock()
		q.waiters--
		if q.waiters == 0 && l.sent[id] == q {
			delete(l.sent, id)
			l.send(frame{kind: cancelCall, id: id})
		}
		l.mu.Unlock()
		return "", ctx.Err()
	}
}

// Native Query callbacks cannot be forcibly interrupted. Cancellation still
// suppresses their response and does not free the worker slot prematurely.
// Go hosts may implement QueryContext to interrupt computation as well.
type contextHost interface {
	QueryContext(context.Context, string) string
}

func (l *link) dispatch(f frame) bool {
	if !utf8.Valid(f.body) || !json.Valid(f.body) {
		return false
	}
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.received[f.id] != nil {
		return false
	}
	select {
	case l.node.workers <- struct{}{}:
	default:
		return l.send(frame{response, f.id, []byte(`{"error":"device busy"}`)})
	}
	ctx, cancel := context.WithTimeout(l.ctx, 30*time.Second)
	l.received[f.id] = cancel
	go func() {
		defer func() {
			cancel()
			l.mu.Lock()
			delete(l.received, f.id)
			l.mu.Unlock()
			<-l.node.workers
		}()
		n := l.node
		n.mu.Lock()
		authorized := n.links[l.peer] == l && n.active != nil && !n.closed
		n.mu.Unlock()
		if !authorized || ctx.Err() != nil {
			return
		}
		var result string
		if h, ok := n.host.(contextHost); ok {
			result = h.QueryContext(ctx, string(f.body))
		} else {
			result = n.host.Query(string(f.body))
		}
		if ctx.Err() != nil {
			return
		}
		if len(result) > maxReply || !utf8.ValidString(result) || !json.Valid([]byte(result)) {
			result = `{"error":"invalid or oversized analytics response"}`
		}
		l.send(frame{response, f.id, []byte(result)})
	}()
	return true
}
