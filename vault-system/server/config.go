package main

import (
	"bufio"
	"crypto/rand"
	"encoding/hex"
	"encoding/json"
	"errors"
	"fmt"
	"log"
	"os"
	"path/filepath"
	"strings"
	"time"
)

// Config đọc từ biến môi trường (hoặc file .env cạnh server). Giá trị mặc định dùng cho máy phát triển.
type Config struct {
	Addr              string
	DSN               string
	SecretsFile       string
	WebDir            string
	BootstrapUser     string
	BootstrapPassword string
	AdminTokenTTL     time.Duration
	CardTokenTTL      time.Duration
	ChallengeTTL      time.Duration
}

func loadConfig() Config {
	loadDotEnv(".env")
	return Config{
		Addr:              env("VAULT_ADDR", "127.0.0.1:8080"),
		DSN:               env("VAULT_DB_DSN", "vault:vault_dev_pw@tcp(127.0.0.1:3306)/vault?parseTime=true&charset=utf8mb4&loc=Local"),
		SecretsFile:       env("VAULT_SECRETS_FILE", "data/secrets.json"),
		WebDir:            env("VAULT_WEB_DIR", "../web/dist"),
		BootstrapUser:     env("VAULT_ADMIN_USER", "admin"),
		BootstrapPassword: env("VAULT_ADMIN_PASSWORD", "admin123"),
		AdminTokenTTL:     8 * time.Hour,
		CardTokenTTL:      30 * time.Minute,
		ChallengeTTL:      2 * time.Minute,
	}
}

func env(key, def string) string {
	if v := strings.TrimSpace(os.Getenv(key)); v != "" {
		return v
	}
	return def
}

// loadDotEnv nạp các dòng KEY=VALUE; biến đã có trong môi trường thì giữ nguyên.
func loadDotEnv(path string) {
	f, err := os.Open(path)
	if err != nil {
		return
	}
	defer f.Close()
	sc := bufio.NewScanner(f)
	for sc.Scan() {
		line := strings.TrimSpace(sc.Text())
		if line == "" || strings.HasPrefix(line, "#") {
			continue
		}
		k, v, ok := strings.Cut(line, "=")
		if !ok {
			continue
		}
		k = strings.TrimSpace(k)
		if _, exists := os.LookupEnv(k); !exists {
			os.Setenv(k, strings.Trim(strings.TrimSpace(v), `"`))
		}
	}
}

// Secrets là các khoá bí mật của server, sinh ngẫu nhiên một lần rồi lưu vào file.
//   - JWTSecret: ký token đăng nhập.
//   - AdminMasterKey: khoá chủ để dẫn xuất adminKey riêng cho từng thẻ.
//     MẤT FILE NÀY = không còn quản trị (khoá / thu hồi trên thẻ) được các thẻ đã phát hành.
//   - RecoveryMasterKey: khoá chủ để dẫn xuất recoveryKey riêng cho từng thẻ (khôi phục khi chủ thẻ
//     quên cả PIN lẫn PUK). Tách riêng khỏi AdminMasterKey: lộ một khoá không kéo theo khoá kia.
//     Ai có khoá này cộng với thẻ trong tay thì mở được két, nên phải giữ kỹ như AdminMasterKey.
type Secrets struct {
	JWTSecret         []byte
	AdminMasterKey    []byte
	RecoveryMasterKey []byte
}

type secretsFile struct {
	Note              string `json:"note"`
	JWTSecret         string `json:"jwtSecret"`
	AdminMasterKey    string `json:"adminMasterKey"`
	RecoveryMasterKey string `json:"recoveryMasterKey,omitempty"`
}

func loadOrCreateSecrets(path string) (*Secrets, error) {
	b, err := os.ReadFile(path)
	if errors.Is(err, os.ErrNotExist) {
		sf := secretsFile{
			Note:              "Khoa bi mat cua Vault server. Hay sao luu file nay; mat no thi khong quan tri va khong khoi phuc duoc cac the da phat hanh.",
			JWTSecret:         randomHex(32),
			AdminMasterKey:    randomHex(32),
			RecoveryMasterKey: randomHex(32),
		}
		if err := os.MkdirAll(filepath.Dir(path), 0o700); err != nil {
			return nil, err
		}
		if b, err = writeSecrets(path, sf); err != nil {
			return nil, err
		}
		log.Printf("Đã tạo file khoá bí mật mới: %s (hãy sao lưu file này)", path)
	} else if err != nil {
		return nil, err
	}
	var sf secretsFile
	if err := json.Unmarshal(b, &sf); err != nil {
		return nil, fmt.Errorf("đọc %s: %w", path, err)
	}
	// File tạo từ trước khi có tính năng khôi phục: bổ sung RecoveryMasterKey, giữ nguyên các khoá cũ.
	// Thẻ phát hành trước đó không có bản bọc khôi phục nên không khôi phục được dù có khoá này.
	if sf.RecoveryMasterKey == "" {
		sf.RecoveryMasterKey = randomHex(32)
		if _, err := writeSecrets(path, sf); err != nil {
			return nil, err
		}
		log.Printf("Đã thêm recoveryMasterKey vào %s (hãy sao lưu lại file này)", path)
	}
	jwtKey, err1 := hex.DecodeString(sf.JWTSecret)
	master, err2 := hex.DecodeString(sf.AdminMasterKey)
	recovery, err3 := hex.DecodeString(sf.RecoveryMasterKey)
	if err1 != nil || err2 != nil || err3 != nil || len(jwtKey) < 32 || len(master) < 16 || len(recovery) < 16 {
		return nil, fmt.Errorf("file %s không hợp lệ", path)
	}
	return &Secrets{JWTSecret: jwtKey, AdminMasterKey: master, RecoveryMasterKey: recovery}, nil
}

func writeSecrets(path string, sf secretsFile) ([]byte, error) {
	out, _ := json.MarshalIndent(sf, "", "  ")
	return out, os.WriteFile(path, out, 0o600)
}

func randomHex(n int) string {
	b := make([]byte, n)
	if _, err := rand.Read(b); err != nil {
		panic(err)
	}
	return hex.EncodeToString(b)
}
