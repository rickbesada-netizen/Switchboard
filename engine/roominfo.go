package main

import (
	"context"
	"errors"
	"sort"
	"strings"
	"time"

	"go.mau.fi/whatsmeow/types"

	waconnector "go.mau.fi/mautrix-whatsapp/pkg/connector"
	"go.mau.fi/mautrix-whatsapp/pkg/waid"
	"maunium.net/go/mautrix/bridgev2"
	"maunium.net/go/mautrix/bridgev2/database"
	"maunium.net/go/mautrix/bridgev2/networkid"
	"maunium.net/go/mautrix/event"
	"maunium.net/go/mautrix/id"
)

// What the network's own app shows on a chat's info page: members, admins, description, group rules.

type infoMember struct {
	UserID id.UserID   `json:"user_id"`
	Also   []id.UserID `json:"also,omitempty"` // the same person under another ID (phone number / hidden number)
	Name   string      `json:"name,omitempty"`
	Avatar string      `json:"avatar,omitempty"`
	Phone  string      `json:"phone,omitempty"`
	Role   string      `json:"role"` // owner, admin, mod or member
	Me     bool        `json:"me,omitempty"`
}

type roomInfo struct {
	Group   bool          `json:"group"`
	Channel bool          `json:"channel,omitempty"`
	Live    bool          `json:"live"` // just fetched, not what was seen earlier
	Note    string        `json:"note,omitempty"`
	Name    string        `json:"name,omitempty"`
	Topic   string        `json:"topic,omitempty"`
	Avatar  string        `json:"avatar,omitempty"`
	About   string        `json:"about,omitempty"`
	Created int64         `json:"created,omitempty"`
	Creator string        `json:"creator,omitempty"`
	Count   int           `json:"count,omitempty"`
	Members []*infoMember `json:"members,omitempty"`
	Rules   *infoRules    `json:"rules,omitempty"`
}

type infoRules struct {
	AdminsSend bool   `json:"admins_send"`
	AdminsEdit bool   `json:"admins_edit"`
	AdminsAdd  bool   `json:"admins_add"`
	Approval   bool   `json:"approval"`
	Disappear  uint32 `json:"disappear"` // seconds
}

func (m *infoMember) fillGhost(ctx context.Context, uid networkid.UserID) {
	if uid == "" {
		return
	}
	g, err := br.GetExistingGhostByID(ctx, uid)
	if err != nil || g == nil {
		return
	}
	if m.Name == "" {
		m.Name = g.Name
	}
	if m.Avatar == "" {
		m.Avatar = string(g.AvatarMXC)
	}
	for _, ident := range g.Identifiers {
		if p, ok := strings.CutPrefix(ident, "tel:"); ok && m.Phone == "" {
			m.Phone = p
		}
	}
}

var roleOrder = map[string]int{"owner": 0, "admin": 1, "mod": 2, "member": 3}

func getRoomInfo(ctx context.Context, roomID id.RoomID) (*roomInfo, error) {
	portal, err := br.GetPortalByMXID(ctx, roomID)
	if err != nil {
		return nil, err
	} else if portal == nil {
		return nil, errors.New("chat not found")
	}
	ctx, cancel := context.WithTimeout(ctx, 20*time.Second)
	defer cancel()

	out := &roomInfo{Group: portal.RoomType != database.RoomTypeDM, Name: portal.Name, Avatar: string(portal.AvatarMXC)}
	if out.Group {
		out.Topic = portal.Topic
	}
	var login *bridgev2.UserLogin
	if u, err := me(ctx); err == nil {
		for _, ul := range u.GetUserLogins() {
			if ul.Client != nil && ul.Client.IsLoggedIn() {
				login = ul
				break
			}
		}
	}
	if login == nil {
		out.Note = "offline"
	} else if wa, ok := login.Client.(*waconnector.WhatsAppClient); ok {
		err = out.fromWhatsApp(ctx, wa, portal)
	} else {
		err = out.fromNetwork(ctx, login, portal)
	}
	if err != nil {
		log.Warn().Err(err).Stringer("room_id", roomID).Msg("Could not fetch chat info, using what was seen earlier")
		out.Note = err.Error()
	}
	if out.Members == nil && !out.Channel {
		out.fromSeen(ctx, roomID, *flagNetwork == "whatsapp")
	}
	sort.SliceStable(out.Members, func(i, j int) bool {
		a, b := out.Members[i], out.Members[j]
		if a.Me != b.Me {
			return a.Me
		}
		if roleOrder[a.Role] != roleOrder[b.Role] {
			return roleOrder[a.Role] < roleOrder[b.Role]
		}
		return strings.ToLower(a.Name) < strings.ToLower(b.Name)
	})
	if len(out.Members) > out.Count {
		out.Count = len(out.Members)
	}
	return out, nil
}

func waName(ctx context.Context, wa *waconnector.WhatsAppClient, jids ...types.JID) string {
	if wa.Client == nil || wa.Client.Store == nil || wa.Client.Store.Contacts == nil {
		return ""
	}
	fallback := ""
	for _, jid := range jids {
		if jid.IsEmpty() {
			continue
		}
		c, err := wa.Client.Store.Contacts.GetContact(ctx, jid)
		if err != nil || !c.Found {
			continue
		}
		if c.FullName != "" {
			return c.FullName
		}
		if fallback == "" {
			fallback = c.PushName
		}
		if fallback == "" {
			fallback = c.BusinessName
		}
	}
	return fallback
}

func (out *roomInfo) fromWhatsApp(ctx context.Context, wa *waconnector.WhatsAppClient, portal *bridgev2.Portal) error {
	jid, err := waid.ParsePortalID(portal.ID)
	if err != nil {
		return err
	}
	switch jid.Server {
	case types.GroupServer:
		g, err := wa.Client.GetGroupInfo(ctx, jid)
		if err != nil {
			return err
		}
		out.Live = true
		out.Name, out.Topic = g.Name, g.Topic
		if !g.GroupCreated.IsZero() {
			out.Created = g.GroupCreated.UnixMilli()
		}
		if !g.OwnerJID.IsEmpty() {
			if wa.IsOwnJID(g.OwnerJID) {
				out.Creator = "You"
			} else {
				owner := &infoMember{Name: waName(ctx, wa, g.OwnerPN, g.OwnerJID)}
				owner.fillGhost(ctx, waid.MakeUserID(g.OwnerJID))
				out.Creator = owner.Name
			}
		}
		out.Count = max(len(g.Participants), g.ParticipantCount)
		out.Rules = &infoRules{
			AdminsSend: g.IsAnnounce, AdminsEdit: g.IsLocked, Approval: g.IsJoinApprovalRequired,
			AdminsAdd: g.MemberAddMode == types.GroupMemberAddModeAdmin, Disappear: g.DisappearingTimer,
		}
		out.Members = make([]*infoMember, 0, len(g.Participants))
		for _, p := range g.Participants {
			if p.Error != 0 {
				continue
			}
			m := &infoMember{Role: "member", Name: waName(ctx, wa, p.PhoneNumber, p.JID, p.LID)}
			if p.IsSuperAdmin {
				m.Role = "owner"
			} else if p.IsAdmin {
				m.Role = "admin"
			}
			pn := p.PhoneNumber
			if pn.IsEmpty() && p.JID.Server == types.DefaultUserServer {
				pn = p.JID
			}
			if !pn.IsEmpty() && pn.Server == types.DefaultUserServer {
				m.Phone = "+" + pn.User
			}
			if wa.IsOwnJID(p.JID) || (!pn.IsEmpty() && wa.IsOwnJID(pn)) {
				m.Me = true
				m.UserID = myMXID
			}
			seen := map[networkid.UserID]bool{}
			for _, j := range []types.JID{p.JID, pn, p.LID} {
				uid := waid.MakeUserID(j)
				if j.IsEmpty() || uid == "" || seen[uid] {
					continue
				}
				seen[uid] = true
				m.fillGhost(ctx, uid)
				if m.UserID == "" {
					m.UserID = mx.FormatGhostMXID(uid)
				} else {
					m.Also = append(m.Also, mx.FormatGhostMXID(uid))
				}
			}
			if m.Name == "" {
				m.Name = p.DisplayName
			}
			out.Members = append(out.Members, m)
		}
	case types.DefaultUserServer, types.HiddenUserServer:
		m := &infoMember{Role: "member"}
		uid := waid.MakeUserID(jid)
		m.UserID = mx.FormatGhostMXID(uid)
		m.fillGhost(ctx, uid)
		if m.Name == "" {
			m.Name = waName(ctx, wa, jid)
		}
		if m.Phone == "" && jid.Server == types.DefaultUserServer {
			m.Phone = "+" + jid.User
		}
		out.Members = []*infoMember{m}
		infos, err := wa.Client.GetUserInfo(ctx, []types.JID{jid})
		if err != nil {
			return err
		}
		out.Live = true
		for _, i := range infos {
			out.About = i.Status
		}
	case types.NewsletterServer:
		out.Channel, out.Group, out.Topic = true, false, portal.Topic
	}
	return nil
}

// Messenger and Instagram: encrypted groups can be asked for, for the others the app keeps the list up to date
func (out *roomInfo) fromNetwork(ctx context.Context, login *bridgev2.UserLogin, portal *bridgev2.Portal) error {
	if !out.Group {
		return nil
	}
	info, err := login.Client.GetChatInfo(ctx, portal)
	if err != nil || info == nil || info.Members == nil {
		return nil
	}
	if len(info.Members.MemberMap) < 2 {
		return nil
	}
	out.Live = true
	if info.Topic != nil {
		out.Topic = *info.Topic
	}
	for uid, cm := range info.Members.MemberMap {
		if cm.Membership != "" && cm.Membership != event.MembershipJoin {
			continue
		}
		m := &infoMember{Me: cm.IsFromMe, UserID: mx.FormatGhostMXID(uid)}
		if m.Me {
			m.UserID = myMXID
		}
		level := 0
		if cm.PowerLevel != nil {
			level = *cm.PowerLevel
		}
		m.Role = roleOf(level, true)
		if cm.UserInfo != nil && cm.UserInfo.Name != nil {
			m.Name = *cm.UserInfo.Name
		}
		m.fillGhost(ctx, uid)
		out.Members = append(out.Members, m)
	}
	return nil
}

// WhatsApp-style groups (also Messenger's encrypted ones) use 50 for admins and 75 for whoever made the group,
// Messenger's and Instagram's own ones 50 for moderators, 75 for admins and 95 for the creator.
func roleOf(level int, waStyle bool) string {
	switch {
	case level >= 95 || (waStyle && level >= 75):
		return "owner"
	case level >= 75 || (waStyle && level >= 50):
		return "admin"
	case level >= 50:
		return "mod"
	}
	return "member"
}

func (out *roomInfo) fromSeen(ctx context.Context, roomID id.RoomID, waStyle bool) {
	members, _ := mx.GetMembers(ctx, roomID)
	levels, _ := mx.GetPowerLevels(ctx, roomID)
	for mxid, mc := range members {
		if mc.Membership != event.MembershipJoin || mxid == mx.bot.mxid {
			continue
		}
		m := &infoMember{UserID: mxid, Name: mc.Displayname, Avatar: string(mc.AvatarURL), Me: mxid == myMXID, Role: roleOf(levels.GetUserLevel(mxid), waStyle)}
		if uid, ok := mx.ParseGhostMXID(mxid); ok {
			m.fillGhost(ctx, uid)
		}
		out.Members = append(out.Members, m)
	}
}
