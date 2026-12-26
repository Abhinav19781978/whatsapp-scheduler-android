package wabridge

import (
	"context"
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
	"sort"
	"strings"
	"sync"
	"time"
	"unicode"

	"go.mau.fi/whatsmeow"
	"go.mau.fi/whatsmeow/appstate"
	"go.mau.fi/whatsmeow/proto/waE2E"
	"go.mau.fi/whatsmeow/store/sqlstore"
	"go.mau.fi/whatsmeow/types"
	"go.mau.fi/whatsmeow/types/events"
	waLog "go.mau.fi/whatsmeow/util/log"
	"google.golang.org/protobuf/proto"
	_ "modernc.org/sqlite"
)

// PairCallback receives asynchronous pairing status updates from Go into Kotlin.
type PairCallback interface {
	OnCode(code string)
	OnConnected(phone string)
	OnError(message string)
}

var (
	mu          sync.Mutex
	activePair  *whatsmeow.Client
	activeStore *sqlstore.Container
)

func digitsOnly(raw string) string {
	var b strings.Builder
	for _, r := range raw {
		if unicode.IsDigit(r) {
			b.WriteRune(r)
		}
	}
	return b.String()
}

func openStore(ctx context.Context, dbDir string) (*sqlstore.Container, error) {
	if err := os.MkdirAll(dbDir, 0o700); err != nil {
		return nil, fmt.Errorf("create db dir: %w", err)
	}
	dbPath := filepath.Join(dbDir, "wa_session.db")
	dsn := fmt.Sprintf("file:%s?_pragma=foreign_keys(1)&_pragma=busy_timeout(5000)&_pragma=journal_mode(WAL)", dbPath)
	dbLog := waLog.Noop
	return sqlstore.New(ctx, "sqlite", dsn, dbLog)
}

// IsLinked returns true if a WhatsApp companion session is already saved locally.
func IsLinked(dbDir string) bool {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()

	dbPath := filepath.Join(dbDir, "wa_session.db")
	if _, err := os.Stat(dbPath); err != nil {
		return false
	}

	container, err := openStore(ctx, dbDir)
	if err != nil {
		return false
	}
	defer container.Close()

	device, err := container.GetFirstDevice(ctx)
	if err != nil || device == nil {
		return false
	}
	return device.ID != nil
}

// GetLinkedPhone returns the linked WhatsApp phone number (e.g. "+919876543210") or "".
func GetLinkedPhone(dbDir string) string {
	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()

	dbPath := filepath.Join(dbDir, "wa_session.db")
	if _, err := os.Stat(dbPath); err != nil {
		return ""
	}

	container, err := openStore(ctx, dbDir)
	if err != nil {
		return ""
	}
	defer container.Close()

	device, err := container.GetFirstDevice(ctx)
	if err != nil || device == nil || device.ID == nil {
		return ""
	}
	return "+" + device.ID.User
}

// CancelPairing stops any active pairing attempt.
func CancelPairing() {
	mu.Lock()
	defer mu.Unlock()
	if activePair != nil {
		activePair.Disconnect()
		activePair = nil
	}
	if activeStore != nil {
		_ = activeStore.Close()
		activeStore = nil
	}
}

// StartPhonePairing resets any old session, connects, requests an 8-digit pairing code,
// and invokes cb.OnConnected(phone) once the user finishes confirming in WhatsApp.
func StartPhonePairing(dbDir string, rawPhone string, cb PairCallback) {
	go func() {
		digits := digitsOnly(rawPhone)
		if len(digits) < 7 || len(digits) > 15 {
			cb.OnError("Enter a valid phone number with country code (7–15 digits).")
			return
		}

		CancelPairing()
		_ = UnlinkAndWipe(dbDir)

		ctx, cancel := context.WithTimeout(context.Background(), 3*time.Minute)
		container, err := openStore(ctx, dbDir)
		if err != nil {
			cancel()
			cb.OnError("Database error: " + err.Error())
			return
		}

		device, err := container.GetFirstDevice(ctx)
		if err != nil {
			_ = container.Close()
			cancel()
			cb.OnError("Device store error: " + err.Error())
			return
		}

		client := whatsmeow.NewClient(device, waLog.Noop)
		done := make(chan struct{})
		var once sync.Once
		finish := func() {
			once.Do(func() {
				close(done)
			})
		}

		client.AddEventHandler(func(evt interface{}) {
			switch evt.(type) {
			case *events.PairSuccess:
				phone := ""
				if client.Store.ID != nil {
					phone = "+" + client.Store.ID.User
				}
				cb.OnConnected(phone)
				// Allow initial key sync to flush before disconnecting
				go func() {
					time.Sleep(4 * time.Second)
					finish()
				}()
			case *events.LoggedOut:
				cb.OnError("WhatsApp rejected or logged out the pairing attempt.")
				finish()
			}
		})

		mu.Lock()
		activePair = client
		activeStore = container
		mu.Unlock()

		if err := client.Connect(); err != nil {
			CancelPairing()
			cancel()
			cb.OnError("Failed to connect to WhatsApp: " + err.Error())
			return
		}

		time.Sleep(1500 * time.Millisecond)

		code, err := client.PairPhone(ctx, digits, true, whatsmeow.PairClientChrome, "Chrome (Android)")
		if err != nil {
			CancelPairing()
			cancel()
			cb.OnError("Could not generate pairing code: " + err.Error())
			return
		}

		cb.OnCode(code)

		select {
		case <-done:
		case <-ctx.Done():
			cb.OnError("Pairing timed out. Please try again.")
		}

		CancelPairing()
		cancel()
	}()
}

// SendTextOnce implements the low-battery "wake-up and send" pattern:
// opens the saved SQLite session, connects briefly, optionally checks registration,
// sends one text message to a phone number or group JID (@g.us), flushes, and disconnects cleanly.
func SendTextOnce(dbDir string, rawTo string, text string, verifyExists bool) error {
	if strings.TrimSpace(text) == "" {
		return errors.New("message text is empty")
	}

	trimmed := strings.TrimSpace(rawTo)
	isJid := strings.Contains(trimmed, "@")
	var digits string
	var parsedJID types.JID

	if isJid {
		j, err := types.ParseJID(trimmed)
		if err != nil || j.User == "" {
			return errors.New("invalid WhatsApp group or recipient ID")
		}
		parsedJID = j
	} else {
		digits = digitsOnly(trimmed)
		if len(digits) < 7 || len(digits) > 15 {
			return errors.New("invalid recipient phone number (include country code)")
		}
	}

	ctx, cancel := context.WithTimeout(context.Background(), 45*time.Second)
	defer cancel()

	container, err := openStore(ctx, dbDir)
	if err != nil {
		return fmt.Errorf("open session db: %w", err)
	}
	defer container.Close()

	device, err := container.GetFirstDevice(ctx)
	if err != nil {
		return fmt.Errorf("load device: %w", err)
	}
	if device == nil || device.ID == nil {
		return errors.New("WhatsApp is not linked yet")
	}

	client := whatsmeow.NewClient(device, waLog.Noop)
	connected := make(chan struct{}, 1)
	loggedOut := make(chan struct{}, 1)

	client.AddEventHandler(func(evt interface{}) {
		switch evt.(type) {
		case *events.Connected:
			select {
			case connected <- struct{}{}:
			default:
			}
		case *events.LoggedOut:
			select {
			case loggedOut <- struct{}{}:
			default:
			}
		}
	})

	if err := client.Connect(); err != nil {
		return fmt.Errorf("connect: %w", err)
	}
	defer client.Disconnect()

	select {
	case <-connected:
	case <-loggedOut:
		return errors.New("LOGGED_OUT: WhatsApp unlinked this phone. Open app to re-link.")
	case <-ctx.Done():
		return errors.New("connection timed out (check internet)")
	}

	var targetJID types.JID
	if isJid {
		targetJID = parsedJID
	} else {
		targetJID = types.NewJID(digits, types.DefaultUserServer)
		if verifyExists {
			resp, err := client.IsOnWhatsApp(ctx, []string{"+" + digits})
			if err == nil && len(resp) > 0 {
				if !resp[0].IsIn {
					return fmt.Errorf("+%s is not registered on WhatsApp", digits)
				}
				if resp[0].JID.User != "" {
					targetJID = resp[0].JID
				}
			}
		}
	}

	msg := &waE2E.Message{
		Conversation: proto.String(text),
	}
	if _, err := client.SendMessage(ctx, targetJID, msg); err != nil {
		return fmt.Errorf("send failed: %w", err)
	}

	// Give Signal session keys a brief moment to persist cleanly
	time.Sleep(1500 * time.Millisecond)
	return nil
}

// UnlinkAndWipe logs out remotely if possible and removes all local session database files.
func UnlinkAndWipe(dbDir string) error {
	CancelPairing()

	dbPath := filepath.Join(dbDir, "wa_session.db")
	if _, err := os.Stat(dbPath); err == nil {
		ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
		if container, err := openStore(ctx, dbDir); err == nil {
			if device, err := container.GetFirstDevice(ctx); err == nil && device != nil && device.ID != nil {
				client := whatsmeow.NewClient(device, waLog.Noop)
				if err := client.Connect(); err == nil {
					_ = client.Logout(ctx)
					client.Disconnect()
				}
			}
			_ = container.Close()
		}
		cancel()
	}

	for _, suffix := range []string{"", "-wal", "-shm"} {
		_ = os.Remove(dbPath + suffix)
	}
	return nil
}

type waContactDTO struct {
	Name  string `json:"name"`
	Phone string `json:"phone"`
}

func marshalContactsMap(contacts map[types.JID]types.ContactInfo) (string, error) {
	list := make([]waContactDTO, 0, len(contacts))
	for jid, info := range contacts {
		if jid.Server != types.DefaultUserServer || jid.User == "" {
			continue
		}
		digits := digitsOnly(jid.User)
		if len(digits) < 7 || len(digits) > 15 {
			continue
		}
		name := strings.TrimSpace(info.FullName)
		if name == "" {
			name = strings.TrimSpace(info.FirstName)
		}
		if name == "" {
			name = strings.TrimSpace(info.PushName)
		}
		if name == "" {
			name = strings.TrimSpace(info.BusinessName)
		}
		if name == "" {
			name = "+" + digits
		}
		list = append(list, waContactDTO{Name: name, Phone: digits})
	}

	sort.Slice(list, func(i, j int) bool {
		return strings.ToLower(list[i].Name) < strings.ToLower(list[j].Name)
	})

	out, err := json.Marshal(list)
	if err != nil {
		return "[]", err
	}
	return string(out), nil
}

// GetContactsJson reads cached WhatsApp contacts directly from the local SQLite store.
func GetContactsJson(dbDir string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer cancel()

	dbPath := filepath.Join(dbDir, "wa_session.db")
	if _, err := os.Stat(dbPath); err != nil {
		return "[]", nil
	}

	container, err := openStore(ctx, dbDir)
	if err != nil {
		return "[]", err
	}
	defer container.Close()

	device, err := container.GetFirstDevice(ctx)
	if err != nil || device == nil || device.ID == nil {
		return "[]", nil
	}

	contacts, err := device.Contacts.GetAllContacts(ctx)
	if err != nil {
		return "[]", err
	}
	return marshalContactsMap(contacts)
}

// SyncContacts briefly connects to WhatsApp, refreshes the synced contact store via app-state,
// and returns the updated contacts as a JSON array.
func SyncContacts(dbDir string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 40*time.Second)
	defer cancel()

	container, err := openStore(ctx, dbDir)
	if err != nil {
		return "[]", fmt.Errorf("open session db: %w", err)
	}
	defer container.Close()

	device, err := container.GetFirstDevice(ctx)
	if err != nil {
		return "[]", fmt.Errorf("load device: %w", err)
	}
	if device == nil || device.ID == nil {
		return "[]", errors.New("WhatsApp is not linked yet")
	}

	client := whatsmeow.NewClient(device, waLog.Noop)
	connected := make(chan struct{}, 1)
	loggedOut := make(chan struct{}, 1)

	client.AddEventHandler(func(evt interface{}) {
		switch evt.(type) {
		case *events.Connected:
			select {
			case connected <- struct{}{}:
			default:
			}
		case *events.LoggedOut:
			select {
			case loggedOut <- struct{}{}:
			default:
			}
		}
	})

	if err := client.Connect(); err != nil {
		return "[]", fmt.Errorf("connect: %w", err)
	}
	defer client.Disconnect()

	select {
	case <-connected:
	case <-loggedOut:
		return "[]", errors.New("WhatsApp logged out this phone. Re-link first.")
	case <-ctx.Done():
		return "[]", errors.New("connection timed out (check internet)")
	}

	_ = client.FetchAppState(ctx, appstate.WAPatchCriticalUnblockLow, false, false)
	time.Sleep(1500 * time.Millisecond)

	contacts, err := device.Contacts.GetAllContacts(ctx)
	if err != nil {
		return "[]", err
	}
	return marshalContactsMap(contacts)
}

type waGroupDTO struct {
	JID     string `json:"jid"`
	Name    string `json:"name"`
	Members int    `json:"members"`
}

// GetJoinedGroupsJson briefly connects to WhatsApp and fetches all joined groups as JSON.
func GetJoinedGroupsJson(dbDir string) (string, error) {
	ctx, cancel := context.WithTimeout(context.Background(), 40*time.Second)
	defer cancel()

	container, err := openStore(ctx, dbDir)
	if err != nil {
		return "[]", fmt.Errorf("open session db: %w", err)
	}
	defer container.Close()

	device, err := container.GetFirstDevice(ctx)
	if err != nil {
		return "[]", fmt.Errorf("load device: %w", err)
	}
	if device == nil || device.ID == nil {
		return "[]", errors.New("WhatsApp is not linked yet")
	}

	client := whatsmeow.NewClient(device, waLog.Noop)
	connected := make(chan struct{}, 1)
	loggedOut := make(chan struct{}, 1)

	client.AddEventHandler(func(evt interface{}) {
		switch evt.(type) {
		case *events.Connected:
			select {
			case connected <- struct{}{}:
			default:
			}
		case *events.LoggedOut:
			select {
			case loggedOut <- struct{}{}:
			default:
			}
		}
	})

	if err := client.Connect(); err != nil {
		return "[]", fmt.Errorf("connect: %w", err)
	}
	defer client.Disconnect()

	select {
	case <-connected:
	case <-loggedOut:
		return "[]", errors.New("WhatsApp logged out this phone. Re-link first.")
	case <-ctx.Done():
		return "[]", errors.New("connection timed out (check internet)")
	}

	groups, err := client.GetJoinedGroups(ctx)
	if err != nil {
		return "[]", fmt.Errorf("fetch groups: %w", err)
	}

	list := make([]waGroupDTO, 0, len(groups))
	for _, g := range groups {
		if g == nil || g.JID.User == "" {
			continue
		}
		name := strings.TrimSpace(g.Name)
		if name == "" {
			name = "Unnamed Group"
		}
		list = append(list, waGroupDTO{
			JID:     g.JID.String(),
			Name:    name,
			Members: len(g.Participants),
		})
	}

	sort.Slice(list, func(i, j int) bool {
		return strings.ToLower(list[i].Name) < strings.ToLower(list[j].Name)
	})

	out, err := json.Marshal(list)
	if err != nil {
		return "[]", err
	}
	return string(out), nil
}
