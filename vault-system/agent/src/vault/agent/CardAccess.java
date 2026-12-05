package vault.agent;

// ===================== IMPORT =====================
// java.net.InetSocketAddress: địa chỉ host:port của simulator.
// java.util.concurrent      : CompletableFuture để đặt thời hạn cho việc kết nối (connect() của
//                             simulator có thể chờ mãi nếu đang có chương trình khác giữ nó).
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

// javax.smartcardio: API chuẩn của Java để nói chuyện với thẻ thông minh (có sẵn trong JDK).
//   TerminalFactory: "nhà cung cấp" đầu đọc. Mặc định là PC/SC (đầu đọc USB thật, qua winscard của Windows);
//                    với simulator thì dùng provider socket của Java Card SDK (socketprovider.jar).
//   CardTerminal   : một đầu đọc. waitForCardPresent() chờ có thẻ, connect() mở kết nối.
//   Card           : một kết nối tới thẻ đang cắm. disconnect() để đóng.
//   CardChannel    : kênh gửi lệnh; getBasicChannel() = kênh số 0, kênh mặc định.
//   CommandAPDU    : gói một APDU (CLA INS P1 P2 Lc Data Le) để transmit().
import javax.smartcardio.Card;
import javax.smartcardio.CardException;
import javax.smartcardio.CardTerminal;
import javax.smartcardio.CommandAPDU;
import javax.smartcardio.TerminalFactory;

// Từ bộ test applet (PasswordVault\tester):
//   Simulator: nạp lại applet lên simulator (dùng cho /dev/blank-card)
//   VaultCard: soạn APDU của applet; chỉ cần đưa cho nó một hàm "gửi byte[] -> nhận byte[]"
import vault.tester.Simulator;
import vault.tester.VaultCard;

/**
 * Mở kết nối tới thẻ cho MỖI thao tác rồi đóng lại, có khoá để các thao tác không chen nhau.
 * Nhờ vậy chuỗi ADMIN_CHALLENGE -> ADMIN_AUTH không bao giờ bị lệnh khác chen vào giữa,
 * và simulator được nhả ra giữa các request (console Eclipse vẫn dùng được).
 *
 * reader: "socket:localhost:9025" (simulator) hoặc "pcsc" / "pcsc:<tên đầu đọc>" (thẻ thật).
 *
 * Hai cách dùng thẻ:
 *   with()            : kiểu "mượn rồi trả" cho web. Kết nối -> SELECT -> chạy thao tác -> ngắt. Mỗi request một lần.
 *   openDevSession()  : kiểu "giữ luôn" cho App Android. Kết nối một lần, giữ tới khi closeDevSession().
 * Khi phiên dev đang mở thì with() từ chối (READER_BUSY): simulator chỉ có một kết nối, đang nằm trong tay app.
 *
 * Mọi hàm public đều synchronized: tại một thời điểm chỉ một luồng được làm việc với thẻ,
 * dù HttpServer có 4 luồng nhận request song song.
 */
public class CardAccess {

    // Một thao tác trên thẻ: nhận VaultCard (đã SELECT applet), trả kết quả kiểu T.
    // Cho phép ném Exception để lambda bên CardAgent gọi thẳng các hàm VaultCard (vốn khai báo throws Exception).
    public interface CardOp<T> {
        T run(VaultCard vc) throws Exception;
    }

    private final String reader;
    // Kết nối đang được App Android giữ qua /dev/session/*. null = không có phiên dev nào.
    private Card devSessionCard;

    public CardAccess(String reader) {
        this.reader = reader;
    }

    public String reader() {
        return reader;
    }

    // ============================== Phiên dev (App Android) ==============================

    /** Mở một phiên kết nối giữ nguyên (dùng cho chế độ --dev với Android Emulator). */
    // Đóng phiên cũ (nếu app trước đó bị tắt ngang mà chưa đóng), kết nối, SELECT applet để chắc thẻ có applet Vault,
    // đọc trạng thái trả cho app, rồi GIỮ kết nối trong devSessionCard. Lỗi ở bước nào thì ngắt ngay, không giữ gì.
    public synchronized VaultCard.Status openDevSession() {
        closeDevSession();
        Card card = connect();
        try {
            // VaultCard cần một "Transport": hàm nhận APDU dạng byte[] và trả phản hồi byte[].
            // Lambda dưới đây chính là Transport: bọc byte[] thành CommandAPDU, gửi qua kênh cơ bản, lấy byte[] ra.
            VaultCard vc = new VaultCard(cmd -> card.getBasicChannel().transmit(new CommandAPDU(cmd)).getBytes());
            VaultCard.Resp sel = vc.select();
            if (!sel.ok()) {
                throw new AgentException(409, "NO_APPLET",
                        String.format("Thẻ không có applet Vault (SELECT trả %04X)", sel.sw()), sel.sw());
            }
            VaultCard.Status status = vc.getStatus();
            this.devSessionCard = card;
            return status;
        } catch (AgentException e) {
            disconnectQuietly(card);
            throw e;
        } catch (CardException e) {
            disconnectQuietly(card);
            throw new AgentException(503, "CARD_IO", "Mất kết nối với thẻ: " + e.getMessage());
        } catch (Exception e) {
            disconnectQuietly(card);
            throw new AgentException(500, "CARD_ERROR", "Lỗi khi mở phiên thẻ: " + e.getMessage());
        }
    }

    /** Truyền một lệnh APDU thô trên phiên dev đang mở, giữ nguyên trạng thái RAM (PIN) trên thẻ. */
    // Agent không đọc hiểu lệnh: trả nguyên byte phản hồi (dữ liệu + SW) cho app tự xử lý.
    // Mất kết nối giữa chừng (simulator bị tắt...) thì dọn phiên luôn, để lần sau app mở phiên mới.
    public synchronized byte[] transmitDevSession(byte[] command) {
        if (devSessionCard == null) {
            throw new AgentException(409, "NO_SESSION", "Phiên dev chưa mở - hãy gọi /dev/session/open trước");
        }
        try {
            return devSessionCard.getBasicChannel().transmit(new CommandAPDU(command)).getBytes();
        } catch (CardException e) {
            closeDevSession();
            throw new AgentException(503, "CARD_IO", "Mất kết nối với thẻ trong phiên dev: " + e.getMessage());
        }
    }

    /** Đóng phiên dev và nhả kết nối simulator/đầu đọc. */
    public synchronized void closeDevSession() {
        if (devSessionCard != null) {
            disconnectQuietly(devSessionCard);
            devSessionCard = null;
        }
    }

    // disconnect(false): đóng kết nối mà không yêu cầu reset thẻ. Lỗi khi đóng thì bỏ qua,
    // vì lúc này kết nối thường đã hỏng sẵn và không còn gì để cứu.
    private static void disconnectQuietly(Card card) {
        if (card == null) {
            return;
        }
        try {
            card.disconnect(false);
        } catch (CardException ignored) {
            // bỏ qua
        }
    }

    // ============================== Thao tác cho web ==============================

    // Khuôn chung cho mọi thao tác của web (GET /card, /card/issue, /card/sign, /card/admin):
    //   1. Phiên dev đang mở -> READER_BUSY (simulator đang thuộc về app).
    //   2. Kết nối thẻ (connect: chờ tối đa 1,5 s có thẻ, 3 s để kết nối).
    //   3. SELECT applet Vault (AID 11 22 33 44 55 00 01). Không có applet -> NO_APPLET.
    //      SELECT cũng xoá mọi phiên cũ trên thẻ (RAM CLEAR_ON_DESELECT), nên mỗi request bắt đầu sạch.
    //   4. Chạy op. Mọi lệnh trong op đi trên CÙNG một kết nối, không request nào khác chen vào (synchronized).
    //   5. finally: luôn ngắt kết nối, dù thành công hay lỗi, để nhả simulator.
    // Lỗi được đổi thành AgentException có mã HTTP phù hợp để CardAgent trả về web.
    public synchronized <T> T with(CardOp<T> op) {
        if (devSessionCard != null) {
            throw new AgentException(503, "READER_BUSY",
                    "Đầu đọc đang được giữ bởi phiên App Android dev - hãy ngắt kết nối trên App");
        }
        Card card = connect();
        try {
            VaultCard vc = new VaultCard(cmd -> card.getBasicChannel().transmit(new CommandAPDU(cmd)).getBytes());
            VaultCard.Resp sel = vc.select();
            if (!sel.ok()) {
                throw new AgentException(409, "NO_APPLET",
                        String.format("Thẻ không có applet Vault (SELECT trả %04X)", sel.sw()), sel.sw());
            }
            return op.run(vc);
        } catch (AgentException e) {
            throw e;
        } catch (CardException e) {
            throw new AgentException(503, "CARD_IO", "Mất kết nối với thẻ: " + e.getMessage());
        } catch (Exception e) {
            throw new AgentException(500, "CARD_ERROR", "Lỗi khi làm việc với thẻ: " + e);
        } finally {
            try {
                card.disconnect(false);
            } catch (CardException ignored) {
                // bỏ qua
            }
        }
    }

    /** Dùng cho /dev/blank-card: chạy thao tác trên kênh thô (không SELECT applet). */
    // Không SELECT vì thẻ có thể chưa có applet (hoặc applet sắp bị xoá). Đóng phiên dev trước để lấy lại simulator.
    public synchronized void withRaw(java.util.function.Consumer<Card> op) {
        closeDevSession();
        Card card = connect();
        try {
            op.accept(card);
        } finally {
            try {
                card.disconnect(false);
            } catch (CardException ignored) {
                // bỏ qua
            }
        }
    }

    // ============================== Kết nối ==============================

    // Mở kết nối tới thẻ, có hai thời hạn:
    //   waitForCardPresent(1500): chờ tối đa 1,5 giây cho có thẻ trong đầu đọc. Không có -> NO_CARD.
    //   f.get(3 giây)           : connect() của simulator chặn mãi nếu chương trình khác (console Eclipse) đang giữ nó.
    //                             Chạy connect() ở luồng phụ và chỉ chờ 3 giây; quá hạn -> READER_BUSY.
    // Kết nối "đến muộn" (thành công sau khi đã quá hạn) phải được đóng ngay khi nó tới (thenAccept),
    // nếu không nó sẽ chiếm simulator mà không ai dùng, và mọi request sau đều báo bận.
    private Card connect() {
        try {
            CardTerminal t = terminal();
            if (!t.waitForCardPresent(1500)) {
                throw new AgentException(404, "NO_CARD", "Chưa cắm thẻ vào đầu đọc " + t.getName());
            }
            // Simulator chỉ phục vụ một kết nối: nếu chương trình khác đang giữ, connect() sẽ chờ mãi.
            // Đặt thời hạn 3 giây; kết nối nào đến muộn thì đóng ngay để không chiếm simulator.
            // connect("*"): chấp nhận mọi giao thức truyền (T=0 hoặc T=1), để thẻ tự chọn.
            CompletableFuture<Card> f = CompletableFuture.supplyAsync(() -> {
                try {
                    return t.connect("*");
                } catch (CardException e) {
                    throw new CompletionException(e);
                }
            });
            try {
                return f.get(3, TimeUnit.SECONDS);
            } catch (TimeoutException e) {
                f.thenAccept(late -> {
                    try {
                        late.disconnect(false);
                    } catch (CardException ignored) {
                        // bỏ qua
                    }
                });
                throw new AgentException(503, "READER_BUSY",
                        "Đầu đọc / simulator đang bận - có thể console APDU của Eclipse đang giữ kết nối, hãy Disconnect");
            } catch (ExecutionException e) {
                // Lỗi bên trong luồng phụ bị bọc trong ExecutionException; gỡ ra lỗi gốc để báo cho đúng.
                throw e.getCause() instanceof Exception ex ? ex : e;
            }
        } catch (AgentException e) {
            throw e;
        } catch (Exception e) {
            String hint = reader.startsWith("socket")
                    ? " - simulator chưa chạy, hoặc đang bị chương trình khác (console APDU của Eclipse) giữ kết nối"
                    : "";
            throw new AgentException(503, "NO_READER", "Không kết nối được " + reader + hint + " (" + e.getMessage() + ")");
        }
    }

    // Chọn đầu đọc theo chuỗi reader:
    //   "socket:localhost:9025": provider socket của Java Card SDK, nối tới simulator jcsw.exe ở cổng đó.
    //                            Tên "SocketCardTerminalFactoryType" / "SocketCardTerminalProvider" do
    //                            socketprovider.jar đăng ký (agent.ps1 thêm jar này vào module path).
    //   "pcsc:<tên>"           : đầu đọc PC/SC có đúng tên đó, như Windows liệt kê.
    //   "pcsc"                 : đầu đọc đầu tiên đang có thẻ; không cái nào có thẻ thì lấy cái đầu tiên.
    private CardTerminal terminal() throws Exception {
        String[] p = reader.split(":", 2);
        if (p[0].equals("socket")) {
            String[] hp = p[1].split(":");
            TerminalFactory tf = TerminalFactory.getInstance("SocketCardTerminalFactoryType",
                    List.of(new InetSocketAddress(hp[0], Integer.parseInt(hp[1]))), "SocketCardTerminalProvider");
            return tf.terminals().list().get(0);
        }
        List<CardTerminal> list = TerminalFactory.getDefault().terminals().list();
        if (list.isEmpty()) {
            throw new AgentException(503, "NO_READER", "Không tìm thấy đầu đọc thẻ PC/SC nào");
        }
        if (p.length > 1 && !p[1].isBlank()) {
            for (CardTerminal t : list) {
                if (t.getName().equals(p[1])) {
                    return t;
                }
            }
            throw new AgentException(503, "NO_READER", "Không có đầu đọc tên " + p[1]);
        }
        for (CardTerminal t : list) {
            if (t.isCardPresent()) {
                return t;
            }
        }
        return list.get(0);
    }

    // ============================== Nạp lại applet ==============================

    /** Nạp lại applet trên simulator: giả lập cắm một thẻ trắng mới. */
    // Simulator.redeploy (bộ test) dùng AMService của Java Card SDK (chuẩn GlobalPlatform):
    // gỡ instance applet cũ, gỡ package, nạp file CAP mới rồi cài lại. Mọi dữ liệu thẻ cũ mất hết.
    public void redeploy(String capPath, String propsPath) {
        withRaw(card -> {
            try {
                Simulator.redeploy(card.getBasicChannel(), capPath, propsPath);
            } catch (Exception e) {
                throw new AgentException(500, "DEPLOY_FAILED", "Nạp applet thất bại: " + e.getMessage());
            }
        });
    }
}
