package main

import (
	"crypto"
	"crypto/aes"
	"crypto/hmac"
	"crypto/rand"
	"crypto/rsa"
	"crypto/sha256"
	"encoding/hex"
	"errors"
	"fmt"
	"math/big"
	"regexp"
	"strings"
	"sync"
	"time"
)

// Các hằng số phải khớp với VaultApplet.
var authPrefix = []byte("VAULTAUTH")

const (
	challengeLen      = 32
	adminChallengeLen = 16
	rsaModulusLen     = 256
)

var cardIDPattern = regexp.MustCompile(`^[A-Z0-9]{8}$`)

func validCardID(id string) bool { return cardIDPattern.MatchString(id) }

// deriveAdminKey: adminKey riêng của từng thẻ = HMAC-SHA256(khoá chủ, "VAULT-ADMIN-KEY" | cardId)[0..15].
// Lộ khoá của một thẻ không ảnh hưởng các thẻ khác.
func deriveAdminKey(master []byte, cardID string) []byte {
	mac := hmac.New(sha256.New, master)
	mac.Write([]byte("VAULT-ADMIN-KEY"))
	mac.Write([]byte(cardID))
	return mac.Sum(nil)[:16]
}

// deriveRecoveryKey: recoveryKey riêng của từng thẻ = HMAC-SHA256(khoá chủ khôi phục, "VAULT-RECOVERY-KEY" | cardId)[0..15].
// Thẻ dùng nó để bọc Master Key lúc ISSUE (mkByRecovery) nhưng không lưu nó, nên chỉ server mở lại được.
func deriveRecoveryKey(master []byte, cardID string) []byte {
	mac := hmac.New(sha256.New, master)
	mac.Write([]byte("VAULT-RECOVERY-KEY"))
	mac.Write([]byte(cardID))
	return mac.Sum(nil)[:16]
}

// recoverTransportLabel phải khớp RECOVER_TRANSPORT trong VaultApplet.
var recoverTransportLabel = []byte("VAULT-RECOV-TRAN")

// recoveryBlob = AES-ECB(K_tran, recoveryKey), K_tran = SHA256("VAULT-RECOV-TRAN" | adminKey)[0..15].
// Đây là dữ liệu gửi kèm lệnh ADMIN_RECOVER: agent chỉ thấy blob, không thấy recoveryKey.
// Dùng SHA-256 (không phải AES với adminKey) vì app xin được AES(adminKey, x) với x tuỳ ý qua
// /pending/response; nếu K_tran là một phép AES của adminKey thì app tự tính được K_tran.
func recoveryBlob(adminKey, recoveryKey []byte) ([]byte, error) {
	h := sha256.New()
	h.Write(recoverTransportLabel)
	h.Write(adminKey)
	block, err := aes.NewCipher(h.Sum(nil)[:16])
	if err != nil {
		return nil, err
	}
	if len(recoveryKey) != aes.BlockSize {
		return nil, errors.New("recoveryKey phải dài 16 byte")
	}
	out := make([]byte, aes.BlockSize)
	block.Encrypt(out, recoveryKey)
	return out, nil
}

// Phạm vi quyền admin (P1 của ADMIN_AUTH), phải khớp ADMIN_SCOPE_xxx trong VaultApplet.
// Agent tại quầy dùng toàn quyền (0); app đồng bộ thao tác chờ chỉ nhận phạm vi của đúng thao tác đó.
var pendingScopes = map[string]byte{"LOCK": 1, "UNLOCK": 2, "REVOKE": 3}

var adminScopeLabel = []byte("VAULT-ADM-SCOPE")

// adminScopeKey = SHA256("VAULT-ADM-SCOPE" | phạm vi | adminKey)[0..15]: khoá chỉ mở được một loại lệnh admin.
// Dùng SHA-256 nên có bao nhiêu phản hồi AES(khoá phạm vi, x) cũng không suy ra được adminKey hay phạm vi khác.
func adminScopeKey(adminKey []byte, scope byte) []byte {
	h := sha256.New()
	h.Write(adminScopeLabel)
	h.Write([]byte{scope})
	h.Write(adminKey)
	return h.Sum(nil)[:16]
}

// adminResponse = AES-128-CBC(adminKey, IV = 0, challenge 16 byte) - một khối nên bằng AES-ECB.
func adminResponse(key, challenge []byte) ([]byte, error) {
	if len(challenge) != adminChallengeLen {
		return nil, fmt.Errorf("challenge admin phải dài %d byte", adminChallengeLen)
	}
	block, err := aes.NewCipher(key)
	if err != nil {
		return nil, err
	}
	out := make([]byte, adminChallengeLen)
	block.Encrypt(out, challenge)
	return out, nil
}

// parseRSAPublicKey kiểm tra modulus 2048 bit và số mũ hợp lý.
func parseRSAPublicKey(modulus, exponent []byte) (*rsa.PublicKey, error) {
	if len(modulus) != rsaModulusLen || modulus[0]&0x80 == 0 {
		return nil, errors.New("modulus phải là số 2048 bit (256 byte)")
	}
	if len(exponent) == 0 || len(exponent) > 4 {
		return nil, errors.New("số mũ không hợp lệ")
	}
	e := new(big.Int).SetBytes(exponent)
	if e.Int64() < 3 || e.Bit(0) == 0 {
		return nil, errors.New("số mũ không hợp lệ")
	}
	return &rsa.PublicKey{N: new(big.Int).SetBytes(modulus), E: int(e.Int64())}, nil
}

// verifyCardSignature kiểm tra chữ ký SHA256withRSA (PKCS#1 v1.5) của thẻ trên
// thông điệp "VAULTAUTH" | cardId | challenge.
func verifyCardSignature(pub *rsa.PublicKey, cardID string, challenge, sig []byte) error {
	msg := make([]byte, 0, len(authPrefix)+len(cardID)+len(challenge))
	msg = append(msg, authPrefix...)
	msg = append(msg, cardID...)
	msg = append(msg, challenge...)
	h := sha256.Sum256(msg)
	return rsa.VerifyPKCS1v15(pub, crypto.SHA256, h[:], sig)
}

// keyFingerprint: 8 byte đầu của SHA-256(modulus), dạng AB:CD:... để admin đối chiếu.
func keyFingerprint(modulus []byte) string {
	h := sha256.Sum256(modulus)
	parts := make([]string, 8)
	for i := range parts {
		parts[i] = strings.ToUpper(hex.EncodeToString(h[i : i+1]))
	}
	return strings.Join(parts, ":")
}

// ---------------------------------------------------------------- challenge RSA

type pendingChallenge struct {
	cardID  string
	expires time.Time
}

// challengeStore giữ các challenge đã phát; mỗi challenge chỉ dùng được một lần, có hạn.
type challengeStore struct {
	mu  sync.Mutex
	ttl time.Duration
	m   map[string]pendingChallenge
}

func newChallengeStore(ttl time.Duration) *challengeStore {
	return &challengeStore{ttl: ttl, m: map[string]pendingChallenge{}}
}

func (s *challengeStore) issue(cardID string) []byte {
	ch := make([]byte, challengeLen)
	if _, err := rand.Read(ch); err != nil {
		panic(err)
	}
	now := time.Now()
	s.mu.Lock()
	defer s.mu.Unlock()
	for k, v := range s.m {
		if now.After(v.expires) {
			delete(s.m, k)
		}
	}
	s.m[string(ch)] = pendingChallenge{cardID: cardID, expires: now.Add(s.ttl)}
	return ch
}

// take lấy và xoá challenge; trả false nếu không có, hết hạn hoặc không phải của thẻ này.
func (s *challengeStore) take(cardID string, ch []byte) bool {
	s.mu.Lock()
	defer s.mu.Unlock()
	p, ok := s.m[string(ch)]
	if !ok {
		return false
	}
	delete(s.m, string(ch))
	return p.cardID == cardID && time.Now().Before(p.expires)
}
