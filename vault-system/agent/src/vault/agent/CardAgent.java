package vault.agent;

// ===================== IMPORT =====================
// java.io / java.nio      : đọc thân request, ghi thân response (luồng byte, mã hoá UTF-8).
// java.net                : địa chỉ để mở cổng HTTP (InetSocketAddress).
// java.security.interfaces: RSAPublicKey - khoá công khai RSA đọc từ thẻ (modulus n, số mũ e).
// java.util               : Map / List / Set, Base64 (ảnh gửi từ web), HexFormat (đổi byte <-> chuỗi hex).
// java.util.concurrent    : Executors - nhóm luồng xử lý request HTTP.
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.interfaces.RSAPublicKey;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;

// com.sun.net.httpserver: máy chủ HTTP nhỏ có sẵn trong JDK. Không cần Spring hay Tomcat:
// agent chỉ có vài endpoint, chạy trên máy admin, nên càng ít thư viện càng dễ build (scripts\agent.ps1 chỉ gọi javac).
//   HttpServer  : mở cổng, nhận kết nối.
//   HttpExchange: MỘT request + response (đọc method, URL, header, body; ghi status, header, body).
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

// Dùng lại lớp VaultCard của bộ test applet (PasswordVault\tester\src\vault\tester\VaultCard.java).
// VaultCard biết cách soạn từng APDU của applet (ISSUE, VERIFY_PIN, ADMIN_AUTH...) và đọc kết quả.
// Nhờ vậy agent và bộ 303 test dùng CHUNG một chỗ mô tả giao thức: test qua thì agent cũng gửi đúng lệnh.
//   Resp  : kết quả một lệnh = dữ liệu trả về + mã SW 2 byte (9000 = thành công).
//   Status: kết quả GET_STATUS = trạng thái thẻ, mã thẻ, số lượt PIN / PUK còn lại.
import vault.tester.VaultCard;
import vault.tester.VaultCard.Resp;
import vault.tester.VaultCard.Status;

/**
 * Card Agent: chạy trên máy admin, là cầu nối giữa web quản trị (trình duyệt) và thẻ.
 *
 * Vì sao cần agent: trình duyệt không được phép nói chuyện trực tiếp với đầu đọc thẻ hay simulator.
 * Trang web gọi agent qua HTTP (http://127.0.0.1:8765), agent đổi yêu cầu đó thành chuỗi APDU gửi xuống thẻ.
 *
 *   Trình duyệt --HTTP--> Card Agent --APDU--> thẻ (simulator :9025 hoặc đầu đọc PC/SC)
 *                             |
 *                             +--HTTP--> Vault server :8080 (xin adminKey, xin phản hồi ADMIN_AUTH)
 *
 * Chỉ nghe 127.0.0.1. Chỉ nhận request từ các origin cho phép (web quản trị), để một trang web lạ
 * không điều khiển được thẻ. Mọi bí mật (adminKey, phản hồi ADMIN_AUTH) lấy từ Vault server bằng token admin.
 * Agent KHÔNG lưu bí mật nào: tắt agent đi là không còn gì để lộ.
 *
 * Chế độ dev (--dev) bật thêm:
 *   /dev/blank-card  : nạp lại applet = "cắm thẻ trắng mới" trên simulator.
 *   /dev/session/*   : cho App Android (chạy trên emulator) mượn simulator, gửi APDU thô qua agent.
 *
 * Tham số: --port=8765 --server=http://127.0.0.1:8080 --reader=socket:localhost:9025
 *          --origins=http://localhost:5173,http://127.0.0.1:8080
 *          --dev --cap=<vault.cap> --props=<client.config.properties>   (bật /dev/blank-card)
 */
public class CardAgent {

    // ============================== Hằng số ==============================
    static final String VERSION = "1.0";
    // HexFormat.of(): đổi byte[] <-> chuỗi hex chữ thường ("a1b2..."). Mọi dữ liệu nhị phân
    // (challenge, chữ ký, adminKey, APDU) đi qua HTTP/JSON dưới dạng hex vì JSON không chứa được byte thô.
    static final HexFormat HEX = HexFormat.of();
    // Tên trạng thái theo đúng thứ tự giá trị cardState trong applet: 00 = UNISSUED ... 06 = PUK_BLOCKED.
    // Web dùng tên này (stateName) thay vì số để hiển thị.
    static final String[] STATE_NAMES = { "UNISSUED", "ACTIVE", "PIN_BLOCKED", "ADMIN_LOCKED", "REVOKED", "DISABLED",
            "PUK_BLOCKED" };

    // ============================== Thành phần ==============================
    //   cards  : truy cập thẻ (mở kết nối, SELECT applet, chạy thao tác, đóng) - xem CardAccess.java
    //   server : gọi Vault server thay mặt admin - xem ServerClient.java
    //   origins: danh sách trang web được phép gọi agent
    //   dev    : true khi chạy với --dev
    //   cap, props: file CAP của applet và file cấu hình simulator, dùng cho /dev/blank-card
    final CardAccess cards;
    final ServerClient server;
    final Set<String> origins;
    final boolean dev;
    final String cap, props;

    CardAgent(CardAccess cards, ServerClient server, Set<String> origins, boolean dev, String cap, String props) {
        this.cards = cards;
        this.server = server;
        this.origins = origins;
        this.dev = dev;
        this.cap = cap;
        this.props = props;
    }

    // ============================== Khởi động ==============================
    // scripts\agent.ps1 gọi: java ... vault.agent.CardAgent --port=8765 --server=... --reader=... [--dev --cap=... --props=...]
    public static void main(String[] args) throws IOException {
        int port = Integer.parseInt(arg(args, "port", "8765"));
        String serverUrl = arg(args, "server", "http://127.0.0.1:8080");
        String reader = arg(args, "reader", "socket:localhost:9025");
        // Mặc định cho phép web chạy bằng Vite (:5173) và web do server phục vụ (:8080),
        // viết cả "localhost" lẫn "127.0.0.1" vì trình duyệt coi đó là hai origin khác nhau.
        Set<String> origins = Set.of(arg(args, "origins",
                "http://localhost:5173,http://127.0.0.1:5173,http://localhost:8080,http://127.0.0.1:8080").split(","));
        boolean dev = List.of(args).contains("--dev");

        CardAgent agent = new CardAgent(new CardAccess(reader), new ServerClient(serverUrl), origins, dev,
                arg(args, "cap", ""), arg(args, "props", ""));
        // Gắn vào 127.0.0.1 (không phải 0.0.0.0): máy khác trong mạng LAN không gọi được agent.
        // Số 0 = độ dài hàng đợi kết nối mặc định của hệ điều hành.
        HttpServer http = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
        // Một handler duy nhất cho mọi đường dẫn; handle() tự phân luồng theo "METHOD /path".
        http.createContext("/", agent::handle);
        // 4 luồng xử lý song song. Các thao tác trên thẻ vẫn chạy lần lượt từng cái một,
        // vì mọi hàm của CardAccess đều synchronized (thẻ chỉ có một kết nối).
        http.setExecutor(Executors.newFixedThreadPool(4));
        http.start();
        System.out.printf("Card Agent %s: http://127.0.0.1:%d  (thẻ: %s, server: %s%s)%n",
                VERSION, port, reader, serverUrl, dev ? ", CHẾ ĐỘ DEV" : "");
    }

    // ------------------------------------------------------------------ HTTP

    /**
     * Xử lý MỌI request. Thứ tự: kiểm Origin -> trả lời preflight CORS -> đọc body + token
     * -> kiểm token cho thao tác admin -> gọi hàm theo route -> ghi JSON.
     * Lỗi nào cũng thành JSON {error, code, sw?} để web hiện thông báo tiếng Việt.
     */
    void handle(HttpExchange ex) throws IOException {
        // Origin: trình duyệt tự gắn header này khi trang ở địa chỉ A gọi sang địa chỉ B
        // (ở đây trang :8080 gọi agent :8765). Trang web không tự sửa được header này.
        // App Android, curl, PowerShell không gửi Origin -> origin == null -> không bị chặn.
        // Mục đích: chặn một trang web lạ (đang mở trong trình duyệt của admin) lén gọi agent.
        String origin = ex.getRequestHeaders().getFirst("Origin");
        try {
            if (origin != null && !origins.contains(origin)) {
                throw new AgentException(403, "BAD_ORIGIN", "Origin " + origin + " không được phép dùng agent");
            }
            // CORS (Cross-Origin Resource Sharing): trình duyệt chỉ cho trang đọc response
            // nếu response nói rõ "origin này được phép". Vary: Origin để bộ đệm không dùng nhầm response.
            if (origin != null) {
                ex.getResponseHeaders().set("Access-Control-Allow-Origin", origin);
                ex.getResponseHeaders().set("Vary", "Origin");
            }
            // Preflight: trước một POST có JSON hoặc header Authorization, trình duyệt gửi OPTIONS để hỏi
            // "có được gửi không?". Trả 204 (không có body) kèm danh sách method / header được phép.
            //   Allow-Private-Network: Chrome hỏi thêm câu này khi trang gọi vào địa chỉ nội bộ (127.0.0.1).
            //   Max-Age 600: trình duyệt nhớ câu trả lời 10 phút, không hỏi lại mỗi lần.
            if (ex.getRequestMethod().equals("OPTIONS")) {
                ex.getResponseHeaders().set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
                ex.getResponseHeaders().set("Access-Control-Allow-Headers", "Content-Type, Authorization");
                ex.getResponseHeaders().set("Access-Control-Allow-Private-Network", "true");
                ex.getResponseHeaders().set("Access-Control-Max-Age", "600");
                ex.sendResponseHeaders(204, -1);
                return;
            }
            // route = "GET /card", "POST /card/issue"... dùng làm khoá cho switch bên dưới.
            String route = ex.getRequestMethod() + " " + ex.getRequestURI().getPath();
            Map<String, Object> body = ex.getRequestMethod().equals("POST") ? Json.parseObject(readBody(ex)) : Map.of();
            // Token admin (JWT) mà web lấy được lúc đăng nhập. Agent không tự kiểm token này:
            // nó chỉ chuyển tiếp cho server (ServerClient), server mới là bên kiểm.
            String token = bearer(ex);
            // Thao tác cần quyền admin: kiểm tra token TRƯỚC khi động vào thẻ
            if ((route.equals("POST /card/issue") || route.equals("POST /card/admin") || route.equals("POST /card/recover"))
                    && token == null) {
                throw new AgentException(401, "NO_TOKEN", "Thiếu token admin - hãy đăng nhập web quản trị");
            }
            // Bảng định tuyến. Mỗi nhánh trả về một Map, được ghi thành JSON với mã 200.
            //   /health, /card          : web thăm dò mỗi 4 giây để hiện "Agent sẵn sàng / có thẻ"
            //   /card/issue, /card/admin, /card/recover: cần token admin (đã kiểm ở trên)
            //   /card/sign              : không cần token - ký challenge là việc công khai, server tự kiểm chữ ký
            //   /dev/*                  : chỉ chạy khi --dev (mỗi hàm tự kiểm cờ dev)
            Object result = switch (route) {
                case "GET /health" -> Json.obj("ok", true, "version", VERSION, "reader", cards.reader(), "dev", dev);
                case "GET /card" -> cardStatus();
                case "POST /card/issue" -> issue(body, token);
                case "POST /card/sign" -> sign(body);
                case "POST /card/admin" -> adminAction(body, token);
                case "POST /card/recover" -> recover(body, token);
                case "POST /dev/blank-card" -> blankCard();
                case "POST /dev/session/open" -> openDevSession();
                case "POST /dev/session/apdu" -> transmitDevApdu(body);
                case "POST /dev/session/close" -> closeDevSession();
                default -> throw new AgentException(404, "NOT_FOUND", "Không có " + route);
            };
            send(ex, 200, result);
        // Ba tầng bắt lỗi:
        //   AgentException          : lỗi đã lường trước (thẻ trả SW lỗi, đầu đọc bận...) -> đúng mã HTTP của nó
        //   IllegalArgumentException: JSON sai, chuỗi hex sai (HEX.parseHex) -> 400
        //   RuntimeException khác   : lỗi lập trình -> 500, in stack trace ra cửa sổ agent để sửa
        } catch (AgentException e) {
            send(ex, e.status, Json.obj("error", e.getMessage(), "code", e.code,
                    "sw", e.sw == null ? null : String.format("%04X", e.sw)));
        } catch (IllegalArgumentException e) {
            send(ex, 400, Json.obj("error", "Dữ liệu không hợp lệ: " + e.getMessage(), "code", "BAD_REQUEST"));
        } catch (RuntimeException e) {
            e.printStackTrace();
            send(ex, 500, Json.obj("error", "Lỗi agent: " + e, "code", "INTERNAL"));
        }
    }

    // ------------------------------------------------------------------ thao tác

    /** GET /card: trạng thái thẻ đang cắm. Không có thẻ / không có đầu đọc thì present = false. */
    // Không ném lỗi ra ngoài: "chưa có thẻ" hay "đầu đọc bận" là tình huống bình thường khi web thăm dò,
    // nên trả 200 kèm present = false và code (NO_CARD, READER_BUSY...) để web hiện đúng dòng trạng thái.
    Map<String, Object> cardStatus() {
        try {
            return cards.with(vc -> statusJson(vc.getStatus()));
        } catch (AgentException e) {
            return Json.obj("present", false, "error", e.getMessage(), "code", e.code);
        }
    }

    // Đổi kết quả GET_STATUS thành JSON cho web / app.
    // Thẻ trắng chưa được nạp mã thẻ nên trả cardId = null thay vì chuỗi vô nghĩa.
    static Map<String, Object> statusJson(Status s) {
        return Json.obj("present", true, "state", s.state(), "stateName", stateName(s.state()),
                "cardId", s.state() == VaultCard.STATE_UNISSUED ? null : s.cardId(),
                "pinTriesLeft", s.pinTriesLeft(), "pukTriesLeft", s.pukTriesLeft());
    }

    /**
     * POST /card/issue {cardId, pin, puk, profile:{name, dob, email, phone}, avatarBase64}
     * Phát hành thẻ trắng: lấy adminKey từ server -> ISSUE -> VERIFY_PIN -> SET_PROFILE -> SET_AVATAR -> GET_PUBKEY.
     * Bước đăng ký khoá công khai và kiểm tra RSA do web gọi server sau đó.
     *
     * Đây là bước 2 trong 5 bước của trang "Phát hành thẻ". Mọi lệnh chạy trong MỘT kết nối (cards.with),
     * nên không có thao tác nào khác chen vào giữa ISSUE và GET_PUBKEY.
     * Trả về: khoá công khai (modulus 256 byte, số mũ) + danh sách bước đã làm để web hiện tiến độ.
     */
    Map<String, Object> issue(Map<String, Object> body, String token) {
        // Đọc và kiểm dữ liệu TRƯỚC khi mở kết nối tới thẻ: dữ liệu sai thì báo ngay, thẻ không bị động tới.
        // PIN / PUK / mã thẻ sai định dạng thì để applet tự từ chối (SW 6A80) - applet là nơi kiểm cuối cùng.
        String cardId = str(body, "cardId").toUpperCase();
        String pin = str(body, "pin");
        String puk = str(body, "puk");
        Map<String, Object> profile = map(body, "profile");
        byte[] profileTlv = profileTlv(profile);
        byte[] avatar = body.get("avatarBase64") instanceof String s && !s.isBlank() ? Base64.getDecoder().decode(s) : null;
        // Ảnh tối đa 16 khối x 192 byte = 3 072 byte (giới hạn của applet).
        if (avatar != null && avatar.length > 16 * VaultCard.AVATAR_CHUNK) {
            throw new AgentException(400, "AVATAR_TOO_BIG", "Ảnh tối đa 3 072 byte (hiện " + avatar.length + ")");
        }

        return cards.with(vc -> {
            // ISSUE chỉ chạy được trên thẻ trắng (cardState = 00). Kiểm trước để báo lỗi dễ hiểu
            // thay vì để thẻ trả SW 6985.
            Status st = vc.getStatus();
            if (st.state() != VaultCard.STATE_UNISSUED) {
                throw new AgentException(409, "NOT_BLANK",
                        "Thẻ đang cắm không phải thẻ trắng (trạng thái " + stateName(st.state()) + ", mã " + st.cardId() + ")");
            }
            List<String> steps = new ArrayList<>();
            // Xin adminKey và recoveryKey (mỗi khoá 16 byte) của thẻ này. Server tính bằng HMAC-SHA256 từ hai
            // khoá chủ khác nhau và chỉ trả cho người có token admin. Hai khoá chỉ nằm trong biến đến hết hàm,
            // không ghi ra đâu.
            Map<String, Object> keys = server.post("/api/cards/" + cardId + "/issue-key", token, Map.of());
            byte[] adminKey = HEX.parseHex((String) keys.get("adminKey"));
            byte[] recoveryKey = HEX.parseHex((String) keys.get("recoveryKey"));
            steps.add("Lấy adminKey và recoveryKey của thẻ từ server");

            // ISSUE: thẻ ghi mã thẻ, PIN, PUK, adminKey; tự sinh Master Key và cặp khoá RSA-2048; bọc Master Key
            // bằng PIN, PUK và recoveryKey (thẻ không lưu recoveryKey).
            // Sinh khoá RSA là bước chậm nhất nên đo thời gian để hiện cho người xem.
            long t0 = System.currentTimeMillis();
            check(vc.issue(cardId, pin, puk, adminKey, recoveryKey), "ISSUE");
            java.util.Arrays.fill(recoveryKey, (byte) 0);
            steps.add("ISSUE: thẻ sinh salt, Master Key và cặp khoá RSA-2048 (" + (System.currentTimeMillis() - t0) + " ms)");
            // ISSUE không mở phiên. SET_PROFILE / SET_AVATAR cần phiên PIN, nên xác thực PIN ban đầu trước.
            check(vc.verifyPin(pin), "VERIFY_PIN");
            steps.add("VERIFY_PIN bằng PIN ban đầu");
            if (profileTlv.length > 0) {
                check(vc.setProfile(profileTlv), "SET_PROFILE");
                steps.add("SET_PROFILE (" + profileTlv.length + " byte, mã hoá trên thẻ)");
            }
            if (avatar != null) {
                // writeAvatar tự chia ảnh thành các khối 192 byte và gửi SET_AVATAR lần lượt.
                vc.writeAvatar(avatar);
                steps.add("SET_AVATAR (" + avatar.length + " byte)");
            }
            // GET_PUBKEY gọi 3 lần (nửa đầu modulus, nửa sau modulus, số mũ) vì 256 byte vượt giới hạn
            // 255 byte của một APDU ngắn. Khoá BÍ MẬT không bao giờ ra khỏi thẻ.
            RSAPublicKey pub = vc.getPublicKey();
            steps.add("GET_PUBKEY x3");
            // Đóng phiên PIN: thẻ rời tay admin ở trạng thái chưa đăng nhập.
            vc.logout();
            // BigInteger.toByteArray() có thể trả 257 byte (thêm byte 00 đầu để giữ dấu dương)
            // hoặc ít hơn 256 (khi byte đầu là 0). toFixed chuẩn hoá về đúng 256 byte cho server.
            byte[] mod = toFixed(pub.getModulus().toByteArray(), 256);
            return Json.obj("cardId", cardId, "modulusHex", HEX.formatHex(mod),
                    "exponentHex", HEX.formatHex(pub.getPublicExponent().toByteArray()), "steps", steps);
        });
    }

    /** POST /card/sign {challenge}: INTERNAL_AUTH + GET_SIGNATURE x2. */
    // Xác thực thẻ thật/giả: server sinh challenge 32 byte -> web chuyển cho agent -> thẻ ký -> web gửi chữ ký về server.
    // Agent chỉ là người đưa thư; việc kiểm chữ ký bằng khoá công khai trong CSDL do server làm.
    // Trả kèm cardId để web phát hiện thẻ đang cắm không phải thẻ đang xem.
    Map<String, Object> sign(Map<String, Object> body) {
        byte[] ch = HEX.parseHex(str(body, "challenge"));
        return cards.with(vc -> {
            Status st = vc.getStatus();
            // INTERNAL_AUTH: thẻ ký ("VAULTAUTH" | cardId | challenge) và giữ chữ ký 256 byte trong RAM.
            // GET_SIGNATURE P1 = 0 / 1: đọc hai nửa 128 byte rồi nối lại.
            check(vc.internalAuth(ch), "INTERNAL_AUTH");
            byte[] sig = VaultCard.join(check(vc.getSignaturePart(0), "GET_SIGNATURE").data(),
                    check(vc.getSignaturePart(1), "GET_SIGNATURE").data());
            return Json.obj("cardId", st.cardId(), "signature", HEX.formatHex(sig));
        });
    }

    /**
     * POST /card/admin {cardId, action: LOCK | UNLOCK | REVOKE}
     * ADMIN_CHALLENGE -> server tính phản hồi -> ADMIN_AUTH -> thao tác, trong cùng một kết nối.
     *
     * Vì sao phải "trong cùng một kết nối": challenge admin trên thẻ chỉ sống đúng MỘT lệnh. Bất kỳ APDU nào
     * chen vào giữa 0x70 và 0x71 (kể cả SELECT của một request khác) đều xoá nó. cards.with() giữ kết nối
     * và khoá synchronized suốt cả chuỗi, nên không request nào khác chen vào được.
     * Agent không biết adminKey: lần nào cũng phải nhờ server tính phản hồi, bằng token admin của người đang đăng nhập.
     */
    Map<String, Object> adminAction(Map<String, Object> body, String token) {
        String cardId = str(body, "cardId").toUpperCase();
        String action = str(body, "action");
        if (!Set.of("LOCK", "UNLOCK", "REVOKE").contains(action)) {
            throw new AgentException(400, "BAD_ACTION", "action phải là LOCK, UNLOCK hoặc REVOKE");
        }
        return cards.with(vc -> {
            // Chặn nhầm thẻ: admin đang xem SC000001 nhưng thẻ đang cắm là SC000002.
            Status st = vc.getStatus();
            if (!cardId.equals(st.cardId())) {
                throw new AgentException(409, "WRONG_CARD", "Thẻ đang cắm là " + st.cardId() + ", không phải " + cardId);
            }
            // 1. Thẻ sinh challenge 16 byte ngẫu nhiên.
            byte[] ch = check(vc.adminChallenge(), "ADMIN_CHALLENGE").data();
            // 2. Server suy ra adminKey của thẻ từ khoá chủ rồi tính AES-128(adminKey, challenge).
            String resp = (String) server.post("/api/cards/" + cardId + "/admin-response", token,
                    Json.obj("challenge", HEX.formatHex(ch))).get("response");
            // 3. Thẻ tự tính lại và so. Khớp thì bật quyền admin cho phiên này.
            check(vc.adminAuth(HEX.parseHex(resp)), "ADMIN_AUTH");
            // 4. Thao tác thật: khoá (P1 = 1), mở khoá (P1 = 0) hoặc thu hồi vĩnh viễn.
            switch (action) {
            case "LOCK" -> check(vc.adminLock(true), "ADMIN_LOCK");
            case "UNLOCK" -> check(vc.adminLock(false), "ADMIN_LOCK");
            default -> check(vc.revoke(), "REVOKE");
            }
            // Trả trạng thái MỚI đọc từ thẻ; web sau đó gọi server để cập nhật CSDL cho khớp.
            return statusJson(vc.getStatus());
        });
    }

    /**
     * POST /card/recover {cardId, newPin, newPuk, reason}
     * Chủ thẻ quên cả PIN lẫn PUK: đặt PIN, PUK mới mà không mất dữ liệu. Chỉ làm tại quầy, thẻ cắm vào đầu đọc.
     * Trong một kết nối: kiểm thẻ -> xin blob khôi phục từ server -> ADMIN_CHALLENGE / ADMIN_AUTH -> ADMIN_RECOVER.
     *
     * Agent không thấy recoveryKey: server gửi blob = AES(K_tran, recoveryKey), chỉ thẻ (có adminKey) giải mã được.
     * Server ghi nhật ký RECOVER_KEY mỗi lần cấp blob; web gọi /recovered sau khi thẻ báo thành công.
     */
    Map<String, Object> recover(Map<String, Object> body, String token) {
        String cardId = str(body, "cardId").toUpperCase();
        String newPin = str(body, "newPin");
        String newPuk = str(body, "newPuk");
        String reason = str(body, "reason");
        return cards.with(vc -> {
            Status st = vc.getStatus();
            if (!cardId.equals(st.cardId())) {
                throw new AgentException(409, "WRONG_CARD", "Thẻ đang cắm là " + st.cardId() + ", không phải " + cardId);
            }
            // Kiểm trước để báo lỗi dễ hiểu (applet cũng tự chặn bằng 6985). Không xin blob khi thẻ không cần
            // khôi phục, để nhật ký RECOVER_KEY không có những lần cấp khoá vô ích.
            if (st.state() != VaultCard.STATE_PIN_BLOCKED && st.state() != VaultCard.STATE_PUK_BLOCKED) {
                throw new AgentException(409, "NOT_BLOCKED",
                        "Chỉ khôi phục thẻ đang khoá PIN hoặc khoá PUK (thẻ đang " + stateName(st.state()) + ")");
            }
            // 1. Xin blob trước khi xin challenge: challenge chỉ sống đến lệnh APDU kế tiếp, còn gọi HTTP
            //    ở giữa thì không sao, miễn là không có APDU nào chen vào.
            byte[] blob = HEX.parseHex((String) server.post("/api/cards/" + cardId + "/recovery-blob", token,
                    Json.obj("reason", reason)).get("blob"));
            // 2. Xác thực admin, giống adminAction.
            byte[] ch = check(vc.adminChallenge(), "ADMIN_CHALLENGE").data();
            String resp = (String) server.post("/api/cards/" + cardId + "/admin-response", token,
                    Json.obj("challenge", HEX.formatHex(ch))).get("response");
            check(vc.adminAuth(HEX.parseHex(resp)), "ADMIN_AUTH");
            // 3. Thẻ gỡ Master Key bằng recoveryKey, kiểm tra, rồi bọc lại bằng PIN và PUK mới.
            check(vc.adminRecover(blob, newPin, newPuk), "ADMIN_RECOVER");
            return statusJson(vc.getStatus());
        });
    }

    // ------------------------------------------------------------------ chế độ dev

    /** POST /dev/blank-card: nạp lại applet trên simulator = cắm một thẻ trắng mới (chỉ chế độ dev). */
    // Cần file CAP (--cap, do build-applet.ps1 tạo) và file cấu hình simulator (--props).
    // Thẻ cũ trên simulator mất hẳn: dùng khi muốn phát hành lại từ đầu, hoặc giả lập "rút thẻ ra".
    Map<String, Object> blankCard() {
        if (!dev || cap.isBlank()) {
            throw new AgentException(403, "NOT_DEV", "Chỉ dùng được khi agent chạy với --dev --cap=... --props=...");
        }
        cards.redeploy(cap, props);
        return cardStatus();
    }

    // Ba endpoint /dev/session/* dưới đây phục vụ App Android chạy trên emulator.
    // Emulator không tự nối được tới simulator (jcsw.exe nghe socket trên PC), nên app mượn agent làm dây nối:
    //   open : agent kết nối simulator, SELECT applet và GIỮ kết nối (không đóng sau request như /card/*)
    //   apdu : app gửi một APDU dạng hex, agent chuyển nguyên xuống thẻ, trả nguyên phản hồi (cả SW)
    //   close: agent ngắt kết nối, nhả simulator cho web / Eclipse
    // Phải giữ kết nối vì phiên PIN của applet nằm trong RAM: mở kết nối mới sẽ SELECT lại applet và xoá phiên.
    // Khác /card/*, ở đây agent không hiểu lệnh nào là gì: app tự soạn APDU (VaultCardClient.kt).

    /** POST /dev/session/open: mở kết nối giữ nguyên phiên cho App Android (chỉ chế độ dev). */
    Map<String, Object> openDevSession() {
        if (!dev) {
            throw new AgentException(403, "NOT_DEV", "Chỉ dùng được khi agent chạy với --dev");
        }
        return statusJson(cards.openDevSession());
    }

    /** POST /dev/session/apdu: gửi 1 APDU hex trong phiên dev đang mở. */
    // Body: {"apdu": "8020000006313233343536"} -> {"response": "9000"} (dữ liệu trả về + 2 byte SW cuối).
    Map<String, Object> transmitDevApdu(Map<String, Object> body) {
        if (!dev) {
            throw new AgentException(403, "NOT_DEV", "Chỉ dùng được khi agent chạy với --dev");
        }
        byte[] cmd = HEX.parseHex(str(body, "apdu"));
        byte[] resp = cards.transmitDevSession(cmd);
        return Json.obj("response", HEX.formatHex(resp));
    }

    /** POST /dev/session/close: đóng phiên dev, nhả simulator cho Web / Eclipse. */
    Map<String, Object> closeDevSession() {
        if (!dev) {
            throw new AgentException(403, "NOT_DEV", "Chỉ dùng được khi agent chạy với --dev");
        }
        cards.closeDevSession();
        return Json.obj("ok", true);
    }

    // ------------------------------------------------------------------ tiện ích

    /** Ném lỗi kèm thông báo dễ hiểu nếu lệnh APDU không trả 9000. */
    // Bảng SW đầy đủ nằm trong VaultApplet.java. Ở đây chỉ dịch những mã admin hay gặp khi phát hành / khoá thẻ.
    // 63Cx: sai PIN / PUK, x = số lần còn lại (lấy 4 bit thấp). Mã HTTP 422 = request đúng dạng nhưng thẻ từ chối.
    static Resp check(Resp r, String cmd) {
        if (r.ok()) {
            return r;
        }
        String why = switch (r.sw()) {
            case 0x6982 -> "chưa xác thực";
            case 0x6983 -> "PIN/PUK bị khoá";
            case 0x6985 -> "sai trạng thái thẻ hoặc sai thứ tự lệnh";
            case 0x6A80 -> "dữ liệu sai định dạng (PIN 6-12 ký tự, PUK 8 chữ số, mã thẻ 8 ký tự A-Z 0-9...)";
            case 0x6700 -> "sai độ dài dữ liệu";
            case 0x6D00 -> "applet không hỗ trợ lệnh (thẻ cài applet cũ?)";
            case 0x6300 -> "khoá khôi phục không khớp (thẻ phát hành bằng khoá chủ khác, hoặc trước khi có tính năng khôi phục)";
            default -> (r.sw() & 0xFFF0) == 0x63C0 ? "sai mã, còn " + (r.sw() & 0x0F) + " lần" : "lỗi";
        };
        throw new AgentException(422, "CARD_SW", cmd + " thất bại: " + why + String.format(" (SW %04X)", r.sw()), r.sw());
    }

    // Dựng dữ liệu SET_PROFILE dạng TLV (Tag - Length - Value), mỗi trường một khối:
    //   tag 01 họ tên | 02 ngày sinh | 03 email | 04 số điện thoại
    // Trường bỏ trống thì không gửi. Ví dụ chỉ có tên "An": 01 02 41 6E.
    static byte[] profileTlv(Map<String, Object> p) {
        byte[][] parts = new byte[4][];
        String[] keys = { "name", "dob", "email", "phone" };
        int n = 0;
        for (int k = 0; k < 4; k++) {
            Object v = p.get(keys[k]);
            if (v instanceof String s && !s.isBlank()) {
                parts[n++] = VaultCard.tlv(k + 1, s.trim());
            }
        }
        return VaultCard.join(java.util.Arrays.copyOf(parts, n));
    }

    // Đưa mảng byte về đúng len byte, căn phải (giữ các byte cuối, đệm 0 ở đầu).
    //   257 byte (00 | n)  -> bỏ byte 00 đầu
    //   255 byte           -> thêm một byte 00 đầu
    static byte[] toFixed(byte[] b, int len) {
        byte[] r = new byte[len];
        int copy = Math.min(b.length, len);
        System.arraycopy(b, b.length - copy, r, len - copy, copy);
        return r;
    }

    static String stateName(int s) {
        return s >= 0 && s < STATE_NAMES.length ? STATE_NAMES[s] : "UNKNOWN";
    }

    // Lấy trường chuỗi bắt buộc trong body JSON; thiếu hoặc rỗng thì trả 400.
    static String str(Map<String, Object> m, String k) {
        Object v = m.get(k);
        if (!(v instanceof String s) || s.isBlank()) {
            throw new AgentException(400, "MISSING_FIELD", "Thiếu trường " + k);
        }
        return s;
    }

    // Lấy trường đối tượng con (ví dụ "profile"); không có thì trả Map rỗng.
    @SuppressWarnings("unchecked")
    static Map<String, Object> map(Map<String, Object> m, String k) {
        return m.get(k) instanceof Map ? (Map<String, Object>) m.get(k) : Map.of();
    }

    // Header "Authorization: Bearer <token>" -> "<token>"; không có thì null.
    static String bearer(HttpExchange ex) {
        String h = ex.getRequestHeaders().getFirst("Authorization");
        return h != null && h.startsWith("Bearer ") ? h.substring(7) : null;
    }

    // Đọc tối đa 256 KB thân request (đủ cho ảnh 3 KB dạng Base64), chặn request quá lớn làm đầy bộ nhớ.
    static String readBody(HttpExchange ex) throws IOException {
        try (InputStream in = ex.getRequestBody()) {
            return new String(in.readNBytes(256 * 1024), StandardCharsets.UTF_8);
        }
    }

    // Ghi response JSON. Phải gọi sendResponseHeaders (mã + độ dài) trước khi ghi body.
    static void send(HttpExchange ex, int status, Object body) throws IOException {
        byte[] b = Json.write(body).getBytes(StandardCharsets.UTF_8);
        ex.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        ex.sendResponseHeaders(status, b.length);
        try (OutputStream out = ex.getResponseBody()) {
            out.write(b);
        }
    }

    // Đọc tham số dòng lệnh dạng --ten=gia-tri. Không có thì trả giá trị mặc định.
    // name.length() + 3 = bỏ qua "--" + tên + "=".
    static String arg(String[] args, String name, String def) {
        for (String a : args) {
            if (a.startsWith("--" + name + "=")) {
                return a.substring(name.length() + 3);
            }
        }
        return def;
    }
}
