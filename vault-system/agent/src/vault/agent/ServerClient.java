package vault.agent;

// ===================== IMPORT =====================
// java.net.http: HTTP client có sẵn trong JDK 11+ (HttpClient gửi, HttpRequest dựng request, HttpResponse đọc kết quả).
// java.time.Duration: thời hạn kết nối / chờ phản hồi.
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;

/** Gọi Vault server thay mặt admin (dùng token admin mà web gửi kèm). */
// Agent chỉ gọi server ở hai chỗ, đều là lúc cần bí mật mà agent không được giữ:
//   POST /api/cards/{id}/issue-key       lúc phát hành: lấy adminKey để nạp vào thẻ
//   POST /api/cards/{id}/admin-response  lúc khoá / mở / thu hồi: nhờ server trả lời challenge của thẻ
// Token là JWT admin mà trình duyệt gửi cho agent; agent chuyển nguyên cho server, server mới là bên kiểm token.
// Như vậy quyền admin vẫn do server quyết định: agent không thể tự ý khoá thẻ nếu không có người đăng nhập web.
public class ServerClient {
    private final String baseUrl;
    // Một HttpClient dùng chung cho mọi lần gọi (nó tự giữ và tái sử dụng kết nối). Kết nối quá 5 giây thì bỏ.
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();

    public ServerClient(String baseUrl) {
        // Bỏ dấu "/" thừa ở cuối: "http://127.0.0.1:8080/" + "/api/..." sẽ thành "//api".
        this.baseUrl = baseUrl.replaceAll("/+$", "");
    }

    // POST một JSON tới server, trả JSON kết quả dạng Map.
    // Lỗi được đổi thành AgentException để CardAgent trả về web nguyên mã và thông báo của server:
    //   không gọi được server  -> 502 SERVER_UNREACHABLE
    //   server trả không phải JSON -> 502 SERVER_BAD_RESPONSE
    //   server trả mã >= 400   -> giữ nguyên mã HTTP và code của server (ví dụ 401 khi token hết hạn)
    public Map<String, Object> post(String path, String bearer, Map<String, Object> body) {
        if (bearer == null || bearer.isBlank()) {
            throw new AgentException(401, "NO_TOKEN", "Thiếu token admin (Authorization: Bearer ...)");
        }
        HttpRequest req = HttpRequest.newBuilder(URI.create(baseUrl + path))
                .timeout(Duration.ofSeconds(15))
                .header("Content-Type", "application/json")
                .header("Authorization", "Bearer " + bearer)
                .POST(HttpRequest.BodyPublishers.ofString(Json.write(body), StandardCharsets.UTF_8))
                .build();
        HttpResponse<String> resp;
        try {
            resp = http.send(req, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new AgentException(502, "SERVER_UNREACHABLE", "Không gọi được Vault server " + baseUrl + ": " + e.getMessage());
        }
        Map<String, Object> json;
        try {
            json = Json.parseObject(resp.body());
        } catch (RuntimeException e) {
            throw new AgentException(502, "SERVER_BAD_RESPONSE", "Server trả dữ liệu không phải JSON (HTTP " + resp.statusCode() + ")");
        }
        if (resp.statusCode() >= 400) {
            Object msg = json.get("error");
            throw new AgentException(resp.statusCode(), String.valueOf(json.getOrDefault("code", "SERVER_ERROR")),
                    "Server: " + (msg != null ? msg : "HTTP " + resp.statusCode()));
        }
        return json;
    }
}
