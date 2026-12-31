package engine

import (
	"context"
	"crypto/subtle"
	"errors"
	"time"
)

const inviteLifetime = 2 * time.Minute
const maxDevices = 16

var errPair = errors.New("pairing expired, declined or invalid")

type offer struct {
	Version int    `json:"version"`
	Mode    string `json:"mode"`
	ID      string `json:"id"`
	Name    string `json:"name"`
	Nonce   string `json:"nonce"`
	Expires int64  `json:"expires"`
	Addresses
}

type invitation struct {
	nonce   string
	expires time.Time
	timer   *time.Timer
}

type approval struct {
	id, name string
	expires  time.Time
	answer   chan bool
	decided  bool
}

type join struct {
	id     string
	cancel context.CancelFunc
}

func (n *Node) clearPairingLocked(id string) {
	if id == "*" && n.invite != nil {
		n.invite.timer.Stop()
		n.invite = nil
	}
	if p := n.pending; p != nil && (id == "*" || id == p.id) {
		if !p.decided {
			p.answer <- false
		}
		n.pending = nil
	}
	if j := n.joining; j != nil && (id == "*" || id == j.id) {
		j.cancel()
		n.joining = nil
	}
}

func (n *Node) makeInvite() (string, error) {
	n.mu.Lock()
	r := n.active
	n.mu.Unlock()
	if r == nil || !n.desktop {
		return "", errors.New("enable a connection mode on desktop first")
	}
	a := r.addresses()
	if !a.valid() || (a.Local == "" && a.Remote == "") || (r.mode != "local" && a.Remote == "") {
		return "", errors.New("waiting for a network or authorization")
	}
	i := &invitation{nonce: randomToken(), expires: time.Now().Add(inviteLifetime)}
	n.mu.Lock()
	if n.active != r {
		n.mu.Unlock()
		return "", errUnavailable
	}
	n.clearPairingLocked("*")
	n.invite = i
	i.timer = time.AfterFunc(inviteLifetime, func() {
		n.mu.Lock()
		if n.invite != i {
			n.mu.Unlock()
			return
		}
		n.invite = nil
		n.mu.Unlock()
		n.refreshSecrets()
		n.changed()
	})
	n.mu.Unlock()
	n.refreshSecrets()
	n.changed()
	return encode(offer{version, r.mode, n.id, n.name, i.nonce, i.expires.Unix(), a}), nil
}

// Reserve the nonce before showing any prompt. Reject, timeout, a new QR,
// changing mode and network failure all require a new invitation.
func (n *Node) reserve(r *run, id string, h hello) (*approval, error) {
	n.mu.Lock()
	i := n.invite
	if n.active != r || i == nil || time.Now().After(i.expires) || subtle.ConstantTimeCompare([]byte(h.Nonce), []byte(i.nonce)) != 1 ||
		h.Target != n.name || (len(n.state.Peers) >= maxDevices && n.state.Peers[id].Secret == "") {
		n.mu.Unlock()
		return nil, errPair
	}
	i.timer.Stop()
	n.invite = nil
	p := &approval{id: id, name: h.Name, expires: i.expires, answer: make(chan bool, 1)}
	n.pending = p
	n.mu.Unlock()
	n.changed()
	n.refreshSecrets()
	return p, nil
}

func (n *Node) decide(id string, allow bool) error {
	n.mu.Lock()
	defer n.mu.Unlock()
	p := n.pending
	if p == nil || p.id != id || p.decided || !time.Now().Before(p.expires) {
		return errPair
	}
	p.decided = true
	p.answer <- allow
	n.changed()
	return nil
}

func (n *Node) pair(qr string) error {
	var o offer
	if n.desktop || len(qr) > 4096 || !decode([]byte(qr), &o) || o.Version != version || !validToken(o.ID) || o.ID == n.id || !validToken(o.Nonce) ||
		cleanName(o.Name) == "" || o.Name != cleanName(o.Name) || time.Now().Unix() >= o.Expires || !o.Addresses.valid() {
		return errPair
	}
	n.mu.Lock()
	r := n.active
	if r == nil || r.mode != o.Mode || (r.mode == "local" && o.Remote != "") || o.Method != r.mode {
		n.mu.Unlock()
		return errors.New("choose the same connection mode as the desktop")
	}
	if n.joining != nil || (len(n.state.Peers) >= maxDevices && n.state.Peers[o.ID].Secret == "") {
		n.mu.Unlock()
		return errPair
	}
	ctx, cancel := context.WithDeadline(r, time.Unix(o.Expires, 0))
	ctx, limit := context.WithTimeout(ctx, inviteLifetime)
	j := &join{o.ID, cancel}
	n.joining = j
	n.mu.Unlock()
	defer func() {
		cancel()
		limit()
		n.mu.Lock()
		if n.joining == j {
			n.joining = nil
		}
		n.mu.Unlock()
	}()
	return n.connect(ctx, r, o.ID, o.Addresses, o.Nonce, o.Name, j)
}
