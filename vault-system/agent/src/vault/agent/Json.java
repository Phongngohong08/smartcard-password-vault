package vault.agent;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** JSON tối giản (không cần thư viện ngoài): đọc thành Map/List/String/Double/Boolean/null, ghi ngược lại. */
// Vì sao tự viết: agent được build bằng một lệnh javac trong scripts\agent.ps1, không có Maven/Gradle để kéo
// thư viện (Jackson, Gson). Dữ liệu agent trao đổi rất nhỏ và đơn giản, nên ~200 dòng là đủ.
//
// Ánh xạ kiểu:
//   JSON object {}  <-> Map<String, Object> (LinkedHashMap: giữ đúng thứ tự khoá khi ghi ra)
//   JSON array  []  <-> List<Object>
//   chuỗi "..."     <-> String
//   số              <-> Double (mọi số đều đọc thành Double; khi ghi, số nguyên được ghi không có ".0")
//   true / false    <-> Boolean
//   null            <-> null
//
// Bộ đọc là "recursive descent": mỗi loại giá trị có một hàm đọc riêng, hàm object() / array() gọi lại value()
// cho từng phần tử con. Biến i là vị trí đang đọc trong chuỗi s, các hàm tiến i dần về cuối.
public final class Json {
    private final String s;
    private int i;

    private Json(String s) {
        this.s = s;
    }

    // ------------------------------------------------------------------ đọc

    // Đọc toàn bộ chuỗi thành một giá trị. Sau giá trị chỉ được còn khoảng trắng,
    // còn ký tự khác (ví dụ "{}x") là JSON hỏng.
    public static Object parse(String text) {
        Json p = new Json(text);
        p.ws();
        Object v = p.value();
        p.ws();
        if (p.i != p.s.length()) {
            throw new IllegalArgumentException("JSON thừa ký tự ở vị trí " + p.i);
        }
        return v;
    }

    // Đọc thân request / response, bắt buộc là object. Thân rỗng (POST không có body) coi như {}.
    @SuppressWarnings("unchecked")
    public static Map<String, Object> parseObject(String text) {
        if (text == null || text.isBlank()) {
            return new LinkedHashMap<>();
        }
        Object v = parse(text);
        if (!(v instanceof Map)) {
            throw new IllegalArgumentException("Cần một đối tượng JSON");
        }
        return (Map<String, Object>) v;
    }

    // Nhìn ký tự đầu để biết loại giá trị: { object, [ array, " chuỗi, t/f/n hằng, còn lại là số.
    private Object value() {
        char c = peek();
        switch (c) {
        case '{': return object();
        case '[': return array();
        case '"': return string();
        case 't': expect("true"); return Boolean.TRUE;
        case 'f': expect("false"); return Boolean.FALSE;
        case 'n': expect("null"); return null;
        default: return number();
        }
    }

    // { "khoá": giá trị , "khoá": giá trị }  - i đang ở '{'.
    private Map<String, Object> object() {
        Map<String, Object> m = new LinkedHashMap<>();
        i++;
        ws();
        if (peek() == '}') {
            i++;
            return m;
        }
        while (true) {
            ws();
            String k = string();
            ws();
            if (s.charAt(i++) != ':') {
                throw new IllegalArgumentException("Thiếu ':' ở vị trí " + i);
            }
            ws();
            m.put(k, value());
            ws();
            char c = s.charAt(i++);
            if (c == '}') {
                return m;
            }
            if (c != ',') {
                throw new IllegalArgumentException("Thiếu ',' ở vị trí " + i);
            }
        }
    }

    // [ giá trị , giá trị ]  - i đang ở '['.
    private List<Object> array() {
        List<Object> l = new ArrayList<>();
        i++;
        ws();
        if (peek() == ']') {
            i++;
            return l;
        }
        while (true) {
            ws();
            l.add(value());
            ws();
            char c = s.charAt(i++);
            if (c == ']') {
                return l;
            }
            if (c != ',') {
                throw new IllegalArgumentException("Thiếu ',' ở vị trí " + i);
            }
        }
    }

    // "chuỗi" có ký tự thoát: \n \t \r \b \f, dấu \ + chữ u + 4 chữ số hex (mã Unicode),
    // và \" \\ \/ (nhánh default: lấy nguyên ký tự đứng sau dấu \).
    // Lưu ý khi viết chú thích Java: không được gõ liền dấu \ với chữ u, javac đọc nó như mã Unicode ngay cả trong chú thích.
    private String string() {
        if (s.charAt(i++) != '"') {
            throw new IllegalArgumentException("Cần chuỗi ở vị trí " + i);
        }
        StringBuilder b = new StringBuilder();
        while (true) {
            char c = s.charAt(i++);
            if (c == '"') {
                return b.toString();
            }
            if (c == '\\') {
                char e = s.charAt(i++);
                switch (e) {
                case 'n': b.append('\n'); break;
                case 't': b.append('\t'); break;
                case 'r': b.append('\r'); break;
                case 'b': b.append('\b'); break;
                case 'f': b.append('\f'); break;
                case 'u': b.append((char) Integer.parseInt(s.substring(i, i + 4), 16)); i += 4; break;
                default: b.append(e);
                }
            } else {
                b.append(c);
            }
        }
    }

    // Số: gom mọi ký tự có thể thuộc về một số rồi để Double.parseDouble kiểm. Không gom được ký tự nào
    // nghĩa là gặp thứ không phải giá trị JSON (ví dụ chữ cái lạ).
    private Double number() {
        int start = i;
        while (i < s.length() && "+-0123456789.eE".indexOf(s.charAt(i)) >= 0) {
            i++;
        }
        if (start == i) {
            throw new IllegalArgumentException("Giá trị JSON không hợp lệ ở vị trí " + i);
        }
        return Double.parseDouble(s.substring(start, i));
    }

    // Bắt buộc gặp đúng từ word (true / false / null) tại vị trí hiện tại.
    private void expect(String word) {
        if (!s.startsWith(word, i)) {
            throw new IllegalArgumentException("Cần '" + word + "' ở vị trí " + i);
        }
        i += word.length();
    }

    // Xem ký tự hiện tại mà không tiến i; hết chuỗi giữa chừng là JSON bị cắt.
    private char peek() {
        if (i >= s.length()) {
            throw new IllegalArgumentException("JSON kết thúc đột ngột");
        }
        return s.charAt(i);
    }

    // Bỏ qua khoảng trắng (dấu cách, tab, xuống dòng).
    private void ws() {
        while (i < s.length() && Character.isWhitespace(s.charAt(i))) {
            i++;
        }
    }

    // ------------------------------------------------------------------ ghi

    public static String write(Object v) {
        StringBuilder b = new StringBuilder();
        write(b, v);
        return b.toString();
    }

    // Ghi đệ quy theo kiểu Java của giá trị. Kiểu lạ (không phải các kiểu trên) ghi thành chuỗi toString().
    private static void write(StringBuilder b, Object v) {
        if (v == null) {
            b.append("null");
        } else if (v instanceof String str) {
            quote(b, str);
        } else if (v instanceof Number || v instanceof Boolean) {
            // Double nguyên (3.0) ghi thành 3 cho gọn và để phía nhận (Go, TypeScript) đọc được như số nguyên.
            if (v instanceof Double d && d == Math.rint(d) && !Double.isInfinite(d)) {
                b.append(d.longValue());
            } else {
                b.append(v);
            }
        } else if (v instanceof Map<?, ?> m) {
            b.append('{');
            boolean first = true;
            for (Map.Entry<?, ?> e : m.entrySet()) {
                if (!first) {
                    b.append(',');
                }
                first = false;
                quote(b, String.valueOf(e.getKey()));
                b.append(':');
                write(b, e.getValue());
            }
            b.append('}');
        } else if (v instanceof List<?> l) {
            b.append('[');
            for (int k = 0; k < l.size(); k++) {
                if (k > 0) {
                    b.append(',');
                }
                write(b, l.get(k));
            }
            b.append(']');
        } else {
            quote(b, v.toString());
        }
    }

    // Ghi chuỗi trong dấu nháy, thoát các ký tự đặc biệt. Ký tự điều khiển khác (< 0x20) ghi dạng mã Unicode 4 chữ số hex.
    // Chữ tiếng Việt giữ nguyên (không thoát), cả hai phía đều dùng UTF-8.
    private static void quote(StringBuilder b, String s) {
        b.append('"');
        for (char c : s.toCharArray()) {
            switch (c) {
            case '"': b.append("\\\""); break;
            case '\\': b.append("\\\\"); break;
            case '\n': b.append("\\n"); break;
            case '\r': b.append("\\r"); break;
            case '\t': b.append("\\t"); break;
            default:
                if (c < 0x20) {
                    b.append(String.format("\\u%04x", (int) c));
                } else {
                    b.append(c);
                }
            }
        }
        b.append('"');
    }

    /** Tạo Map theo cặp khoá / giá trị: Json.obj("a", 1, "b", "x"). */
    // Cho phép giá trị null (Map.of() thì không), ví dụ "sw": null trong JSON lỗi.
    public static Map<String, Object> obj(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int k = 0; k < kv.length; k += 2) {
            m.put((String) kv[k], kv[k + 1]);
        }
        return m;
    }
}
