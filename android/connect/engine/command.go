package engine

import (
	"context"
	"encoding/json"
	"errors"
	"sort"
	"strings"
	"time"
	"unicode"
	"unicode/utf8"
)

const maxName = 96

func cleanName(s string) string {
	s = strings.TrimSpace(s)
	if len(s) > maxName || !utf8.ValidString(s) || strings.IndexFunc(s, func(r rune) bool { return !unicode.IsPrint(r) }) >= 0 {
		return ""
	}
	return s
}

type command struct {
	Op, Mode, ID, Name, QR, Request, Token string
}

type device struct {
	Platform      string `json:"platform,omitempty"`
	LastConnected int64  `json:"lastConnected,omitempty"`
	ID            string `json:"id"`
	Name          string `json:"name"`
	Online        bool   `json:"online"`
	Route         string `json:"route"`
	Latency       int64  `json:"latency"`
	Paused        bool   `json:"paused"`
}

type pendingDevice struct {
	ID   string `json:"id"`
	Name string `json:"name"`
}

type status struct {
	ID      string          `json:"id"`
	Mode    string          `json:"mode"`
	Devices []device        `json:"devices"`
	Pending []pendingDevice `json:"pending"`
	AuthURL string          `json:"authURL"`
}

func encode(value any) string {
	b, _ := json.Marshal(value)
	return string(b)
}

func failure(err error) string { return encode(map[string]string{"error": err.Error()}) }

func (n *Node) status() status {
	n.mu.Lock()
	s := status{ID: n.id, Mode: n.state.Mode, Devices: []device{}, Pending: []pendingDevice{}}
	for id, p := range n.state.Peers {
		d := device{ID: id, Platform: p.Platform, LastConnected: p.LastConnected, Name: p.Name, Paused: p.Paused}
		if l := n.links[id]; l != nil && l.ctx.Err() == nil {
			d.Online, d.Route, d.Latency = true, l.route, l.latency.Load()
		}
		s.Devices = append(s.Devices, d)
	}
	if p := n.pending; p != nil && !p.decided && time.Now().Before(p.expires) {
		s.Pending = append(s.Pending, pendingDevice{p.id, p.name})
	}
	r := n.active
	n.mu.Unlock()
	if r != nil && r.remote != nil {
		s.AuthURL = r.remote.AuthURL()
	}
	sort.Slice(s.Devices, func(i, j int) bool { return s.Devices[i].ID < s.Devices[j].ID })
	return s
}

// Command returns a JSON result. Analytics responses pass through unchanged.
// A query token lets the host cancel an in-flight request from another thread.
func (n *Node) Command(request string) string {
	var c command
	if len(request) > 6*maxQuery+4096 || !utf8.ValidString(request) || json.Unmarshal([]byte(request), &c) != nil {
		return failure(errors.New("invalid command"))
	}
	n.mu.Lock()
	closed, invalid := n.closed, n.invalid
	n.mu.Unlock()
	if invalid {
		return failure(errors.New("cannot read secure device settings"))
	}
	if closed {
		return failure(errUnavailable)
	}
	var err error
	switch c.Op {
	case "status":
		return encode(n.status())
	case "mode":
		err = n.setMode(c.Mode)
	case "invite":
		var qr string
		qr, err = n.makeInvite()
		if err == nil {
			return encode(map[string]string{"qr": qr})
		}
	case "cancelPair":
		if !n.desktop {
			return failure(errUnavailable)
		}
		// An invitation must be revocable even after losing the network.
		// Do not depend on being able to issue another one to supersede it.
		n.mu.Lock()
		n.clearPairingLocked("*")
		n.mu.Unlock()
		n.refreshSecrets()
		n.changed()
	case "pair":
		err = n.pair(c.QR)
	case "accept", "reject":
		err = n.decide(c.ID, c.Op == "accept")
	case "rename", "revoke", "disconnect", "reconnect":
		err = n.manage(c)
	case "query":
		var response string
		response, err = n.query(c)
		if err == nil {
			return response
		}
	case "cancel":
		n.mu.Lock()
		if cancel := n.cancels[c.Token]; cancel != nil {
			cancel()
		}
		n.mu.Unlock()
	default:
		err = errors.New("unknown command")
	}
	if err != nil {
		return failure(err)
	}
	return "{}"
}

func (n *Node) manage(c command) error {
	n.mu.Lock()
	if n.closed {
		n.mu.Unlock()
		return errUnavailable
	}
	_, known := n.state.Peers[c.ID]
	if c.ID != "*" && !known {
		n.mu.Unlock()
		return errOffline
	}
	if c.Op == "rename" && (c.ID == "*" || cleanName(c.Name) == "") {
		n.mu.Unlock()
		return errors.New("invalid device name")
	}
	var closing []*link
	if c.Op == "revoke" || c.Op == "disconnect" {
		n.clearPairingLocked(c.ID)
	}
	for id, p := range n.state.Peers {
		if c.ID != "*" && id != c.ID {
			continue
		}
		switch c.Op {
		case "rename":
			p.Name = cleanName(c.Name)
		case "reconnect":
			p.Paused = false
		case "disconnect", "revoke":
			p.Paused = true
			if l := n.links[id]; l != nil {
				delete(n.links, id)
				closing = append(closing, l)
			}
			if r := n.active; r != nil && r.dials[id] != nil {
				r.dials[id]()
				delete(r.dials, id)
			}
		}
		if c.Op == "revoke" {
			delete(n.state.Peers, id)
		} else {
			n.state.Peers[id] = p
		}
		if c.Op == "reconnect" {
			n.reconnectLocked(id)
		}
	}
	n.mu.Unlock()
	for _, l := range closing {
		l.close()
	}
	n.persist()
	n.refreshSecrets()
	n.changed()
	return nil
}

func (n *Node) query(c command) (string, error) {
	if len(c.Request) > maxQuery || len(c.Token) > 128 || !json.Valid([]byte(c.Request)) {
		return "", errors.New("invalid analytics request")
	}
	n.mu.Lock()
	l := n.links[c.ID]
	if l == nil {
		n.mu.Unlock()
		return "", errOffline
	}
	if c.Token != "" && n.cancels[c.Token] != nil {
		n.mu.Unlock()
		return "", errors.New("query token already in use")
	}
	ctx, cancel := context.WithTimeout(l.ctx, 30*time.Second)
	if c.Token != "" {
		n.cancels[c.Token] = cancel
	}
	n.mu.Unlock()
	defer func() {
		cancel()
		if c.Token != "" {
			n.mu.Lock()
			delete(n.cancels, c.Token)
			n.mu.Unlock()
		}
	}()
	result, err := l.call(ctx, c.Request)
	n.mu.Lock()
	current := n.links[c.ID] == l
	n.mu.Unlock()
	if !current || l.ctx.Err() != nil {
		return "", errOffline
	}
	if ctx.Err() != nil {
		return "", errors.New("query canceled or timed out")
	}
	return result, err
}
