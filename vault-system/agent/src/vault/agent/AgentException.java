package vault.agent;

/** Lỗi trả về cho web: mã HTTP + thông báo tiếng Việt (+ SW của thẻ nếu có). */
// Mọi lỗi "đã lường trước" trong agent đều ném lớp này. CardAgent.handle() bắt nó và ghi thành JSON:
//   {"error": "<message>", "code": "<code>", "sw": "6985" hoặc null}
// Kế thừa RuntimeException (unchecked) để ném được từ bên trong lambda mà không phải khai báo throws.
public class AgentException extends RuntimeException {
    // status: mã HTTP trả về (400 dữ liệu sai, 401 thiếu token, 404 không có thẻ, 409 sai thẻ / sai trạng thái,
    //         422 thẻ từ chối lệnh, 502 server lỗi, 503 đầu đọc bận / không có đầu đọc...)
    // code  : mã ngắn cố định để web và app phân nhánh xử lý (READER_BUSY, NO_CARD, CARD_SW, NOT_DEV...)
    // sw    : mã trạng thái 2 byte của thẻ khi lỗi đến từ thẻ (ví dụ 0x6985), không có thì null
    final int status;
    final String code;
    final Integer sw;

    public AgentException(int status, String code, String message) {
        this(status, code, message, null);
    }

    public AgentException(int status, String code, String message, Integer sw) {
        super(message);
        this.status = status;
        this.code = code;
        this.sw = sw;
    }
}
