package vault.tester;

import static vault.tester.Check.*;
import static vault.tester.VaultCard.*;

import java.util.Arrays;

import vault.tester.VaultCard.Status;

/** Giai đoạn 4: admin xác thực, khoá / mở khoá, khôi phục khi quên PIN lẫn PUK, thu hồi. */
public class Stage4Test {

    static void run(VaultCard vc) throws Exception {
        Fixture.issueAndLogin(vc);
        byte[] entry = tlv(TAG_SERVICE, "Gmail");
        byte[] secret = "mat-khau-bi-mat".getBytes();
        VaultCard.require(vc.addEntry(entry));
        VaultCard.require(vc.setPassword(0, secret));
        byte[] key = Fixture.ADMIN_KEY;

        section("Chưa xác thực admin");
        expectSw("ADMIN_LOCK -> 6982", vc.adminLock(true), 0x6982);
        expectSw("REVOKE -> 6982", vc.revoke(), 0x6982);
        expectSw("ADMIN_AUTH khi chưa có challenge -> 6985", vc.adminAuth(new byte[16]), 0x6985);
        expectSw("Phiên PIN không thay được admin: ADMIN_LOCK -> 6982", vc.adminLock(true), 0x6982);

        section("ADMIN_CHALLENGE / ADMIN_AUTH");
        Resp c1 = vc.adminChallenge();
        expectSw("ADMIN_CHALLENGE", c1, 0x9000);
        check("Challenge dài 16 byte", c1.data().length == 16, c1.toString());
        byte[] c2 = vc.adminChallenge().data();
        check("Mỗi lần một challenge khác", !Arrays.equals(c1.data(), c2), "");
        expectSw("Trả lời challenge cũ -> 6982", vc.adminAuth(adminResponse(key, c1.data())), 0x6982);
        expectSw("Challenge đã dùng (dù sai) -> lần sau 6985", vc.adminAuth(adminResponse(key, c2)), 0x6985);

        byte[] wrongKey = random(16);
        expectSw("Sai adminKey -> 6982", vc.adminLogin(wrongKey), 0x6982);
        expectSw("Vẫn chưa xác thực -> ADMIN_LOCK 6982", vc.adminLock(true), 0x6982);

        byte[] c3 = vc.adminChallenge().data();
        VaultCard.require(vc.getStatusRaw());
        expectSw("Có lệnh khác chen giữa challenge và auth -> 6985", vc.adminAuth(adminResponse(key, c3)), 0x6985);
        expectSw("Phản hồi 15 byte -> 6700", vcAuthShort(vc), 0x6700);

        expectSw("Đúng adminKey -> 9000", vc.adminLogin(key), 0x9000);

        section("ADMIN_LOCK");
        expectSw("P1 = 2 -> 6A86", vc.send(INS_ADMIN_LOCK, 2, 0, null, false), 0x6A86);
        expectSw("Mở khoá thẻ đang Hoạt động -> 9000 (không đổi)", vc.adminLock(false), 0x9000);
        expectSw("Khoá thẻ", vc.adminLock(true), 0x9000);
        Status st = vc.getStatus();
        check("Trạng thái = Khoá admin (03)", st.state() == STATE_ADMIN_LOCKED, st.toString());
        expectSw("Khoá lần nữa -> 9000 (không đổi)", vc.adminLock(true), 0x9000);
        expectSw("Phiên PIN bị huỷ -> GET_PASSWORD 6985", vc.getPassword(0), 0x6985);
        expectSw("VERIFY_PIN -> 6985", vc.verifyPin(Fixture.PIN), 0x6985);
        expectSw("CHANGE_PIN -> 6985", vc.changePin(Fixture.PIN, "999999"), 0x6985);
        expectSw("UNBLOCK_PUK -> 6985", vc.unblockPuk(Fixture.PUK, "999999"), 0x6985);
        expectSw("GEN_PASSWORD -> 6985", vc.genPassword(16, 0x0F), 0x6985);
        expectSw("INTERNAL_AUTH vẫn được (để phần mềm nhận ra thẻ)", vc.internalAuth(random(32)), 0x9000);

        VaultCard.require(vc.select());
        expectSw("SELECT lại -> phiên admin mất, ADMIN_LOCK 6982", vc.adminLock(false), 0x6982);
        VaultCard.require(vc.adminLogin(key));
        expectSw("Thẻ đang khoá vẫn xác thực admin được, mở khoá", vc.adminLock(false), 0x9000);
        check("Trạng thái = Hoạt động (01)", vc.getStatus().state() == STATE_ACTIVE, "");
        expectSw("Phiên admin không mở được két -> LIST_SLOTS 6982", vc.listSlots(), 0x6982);
        VaultCard.require(vc.verifyPin(Fixture.PIN));
        expectData("Dữ liệu còn nguyên sau khi mở khoá", vc.getPassword(0), secret);

        section("Phạm vi quyền admin (luồng đồng bộ thao tác chờ của app)");
        expectSw("P1 = 4 -> 6A86", vcAuthScope(vc, key, 4), 0x6A86);
        expectSw("Phản hồi toàn quyền gửi kèm P1 = 1 -> 6982 (sai khoá)", vcAuthMismatch(vc, key, SCOPE_FULL, SCOPE_LOCK), 0x6982);
        expectSw("Phản hồi phạm vi khoá gửi kèm P1 = 0 -> 6982 (không nâng lên toàn quyền được)",
                vcAuthMismatch(vc, key, SCOPE_LOCK, SCOPE_FULL), 0x6982);
        expectSw("Phản hồi phạm vi khoá gửi kèm P1 = 2 -> 6982", vcAuthMismatch(vc, key, SCOPE_LOCK, SCOPE_UNLOCK), 0x6982);
        expectSw("Đăng nhập phạm vi KHOÁ", vc.adminLogin(key, SCOPE_LOCK), 0x9000);
        expectSw("  REVOKE -> 6982", vc.revoke(), 0x6982);
        expectSw("  ADMIN_RECOVER -> 6982", vc.adminRecover(new byte[16], Fixture.PIN, Fixture.PUK), 0x6982);
        expectSw("  ADMIN_LOCK P1 = 2 -> 6982 (P1 lạ đòi toàn quyền)", vc.send(INS_ADMIN_LOCK, 2, 0, null, false), 0x6982);
        expectSw("  Khoá -> 9000", vc.adminLock(true), 0x9000);
        expectSw("  Mở khoá -> 6982 (đang chờ KHOÁ thì app không mở ngược lại được)", vc.adminLock(false), 0x6982);
        check("  Trạng thái = Khoá admin (03)", vc.getStatus().state() == STATE_ADMIN_LOCKED, "");
        expectSw("Đăng nhập phạm vi MỞ KHOÁ", vc.adminLogin(key, SCOPE_UNLOCK), 0x9000);
        expectSw("  Khoá -> 6982", vc.adminLock(true), 0x6982);
        expectSw("  REVOKE -> 6982", vc.revoke(), 0x6982);
        expectSw("  Mở khoá -> 9000", vc.adminLock(false), 0x9000);
        expectSw("Đăng nhập phạm vi THU HỒI", vc.adminLogin(key, SCOPE_REVOKE), 0x9000);
        expectSw("  Khoá -> 6982", vc.adminLock(true), 0x6982);
        expectSw("  Mở khoá -> 6982", vc.adminLock(false), 0x6982);
        expectSw("Challenge mới huỷ phạm vi cũ: đăng nhập sai -> REVOKE 6982",
                vcAuthMismatch(vc, key, SCOPE_FULL, SCOPE_REVOKE), 0x6982);
        expectSw("  REVOKE -> 6982", vc.revoke(), 0x6982);
        check("Vẫn Hoạt động (01)", vc.getStatus().state() == STATE_ACTIVE, "");
        VaultCard.require(vc.verifyPin(Fixture.PIN));

        section("Không khoá được thẻ đang Khoá PIN");
        for (int i = 0; i < 3; i++) {
            vc.verifyPin("000000");
        }
        VaultCard.require(vc.adminLogin(key));
        expectSw("ADMIN_LOCK khi Khoá PIN -> 6985", vc.adminLock(true), 0x6985);
        expectSw("Mở khoá admin khi Khoá PIN -> 6985", vc.adminLock(false), 0x6985);
        check("Vẫn Khoá PIN (02)", vc.getStatus().state() == STATE_PIN_BLOCKED, "");
        VaultCard.require(vc.unblockPuk(Fixture.PUK, Fixture.PIN));

        section("ADMIN_RECOVER từ Khoá PIN (quên cả PIN lẫn PUK)");
        byte[] blob = recoveryBlob(key, Fixture.RECOVERY_KEY);
        String pin2 = "246810";
        String puk2 = "13572468";
        VaultCard.require(vc.select());
        VaultCard.require(vc.adminLogin(key));
        expectSw("Thẻ đang Hoạt động -> 6985", vc.adminRecover(blob, pin2, puk2), 0x6985);
        for (int i = 0; i < 3; i++) {
            vc.verifyPin("000000");
        }
        check("Khoá PIN (02)", vc.getStatus().state() == STATE_PIN_BLOCKED, "");
        expectSw("Chưa xác thực admin -> 6982", vc.adminRecover(blob, pin2, puk2), 0x6982);
        VaultCard.require(vc.adminLogin(key));
        expectSw("Sai recoveryKey -> 6300", vc.adminRecover(recoveryBlob(key, random(16)), pin2, puk2), 0x6300);
        expectSw("blob mã hoá bằng adminKey khác -> 6300",
                vc.adminRecover(recoveryBlob(random(16), Fixture.RECOVERY_KEY), pin2, puk2), 0x6300);
        expectSw("PIN mới 5 ký tự -> 6A80", vc.adminRecover(blob, "12345", puk2), 0x6A80);
        expectSw("PUK mới có chữ -> 6A80", vc.adminRecover(blob, pin2, "1357246a"), 0x6A80);
        expectSw("Thiếu PUK mới -> 6700", vc.send(INS_ADMIN_RECOVER, 0, 0, join(blob, lv(pin2)), false), 0x6700);
        expectSw("blob 15 byte -> 6700",
                vc.send(INS_ADMIN_RECOVER, 0, 0, join(new byte[15], lv(pin2), lv(puk2)), false), 0x6700);
        st = vc.getStatus();
        check("Thử sai không đổi gì: vẫn Khoá PIN, PUK còn 5 lượt",
                st.state() == STATE_PIN_BLOCKED && st.pukTriesLeft() == 5, st.toString());
        expectSw("recoveryKey đúng -> 9000", vc.adminRecover(blob, pin2, puk2), 0x9000);
        st = vc.getStatus();
        check("Hoạt động, PIN 3 lượt, PUK 5 lượt",
                st.state() == STATE_ACTIVE && st.pinTriesLeft() == 3 && st.pukTriesLeft() == 5, st.toString());
        expectSw("Phiên PIN chưa mở -> GET_PASSWORD 6982", vc.getPassword(0), 0x6982);
        expectSw("PIN cũ không dùng được -> 63C2", vc.verifyPin(Fixture.PIN), 0x63C2);
        expectSw("PIN mới đăng nhập được", vc.verifyPin(pin2), 0x9000);
        expectData("Dữ liệu két còn nguyên", vc.getPassword(0), secret);
        expectSw("PUK cũ không dùng được -> 63C4", vc.unblockPuk(Fixture.PUK, pin2), 0x63C4);
        expectSw("PUK mới dùng được", vc.unblockPuk(puk2, pin2), 0x9000);

        section("ADMIN_RECOVER từ Khoá PUK (sai PUK 5 lần)");
        for (int i = 0; i < 5; i++) {
            vc.unblockPuk("00000000", pin2);
        }
        st = vc.getStatus();
        check("Khoá PUK (06)", st.state() == STATE_PUK_BLOCKED, st.toString());
        VaultCard.require(vc.adminLogin(key));
        expectSw("ADMIN_LOCK khi Khoá PUK -> 6985", vc.adminLock(true), 0x6985);
        expectSw("Khôi phục -> 9000", vc.adminRecover(blob, Fixture.PIN, Fixture.PUK), 0x9000);
        expectSw("PIN mới đăng nhập được", vc.verifyPin(Fixture.PIN), 0x9000);
        expectData("Dữ liệu két còn nguyên sau Khoá PUK", vc.getPassword(0), secret);
        expectSw("PUK mới dùng được", vc.unblockPuk(Fixture.PUK, Fixture.PIN), 0x9000);

        section("Khoá PUK lần nữa rồi thu hồi");
        for (int i = 0; i < 5; i++) {
            vc.unblockPuk("00000000", Fixture.PIN);
        }
        check("Khoá PUK (06)", vc.getStatus().state() == STATE_PUK_BLOCKED, "");

        section("REVOKE");
        VaultCard.require(vc.select());
        expectSw("REVOKE khi chưa xác thực -> 6982", vc.revoke(), 0x6982);
        VaultCard.require(vc.adminLogin(key));
        expectSw("REVOKE thẻ đang Khoá PUK", vc.revoke(), 0x9000);
        st = vc.getStatus();
        check("Trạng thái = Thu hồi (04), mã thẻ còn đọc được",
                st.state() == STATE_REVOKED && st.cardId().equals(Fixture.CARD_ID), st.toString());
        expectSw("ADMIN_RECOVER sau thu hồi -> 6982 (phiên admin đã huỷ, không xác thực lại được)",
                vc.adminRecover(blob, Fixture.PIN, Fixture.PUK), 0x6982);
        expectSw("Phiên admin đã bị huỷ -> ADMIN_LOCK 6982", vc.adminLock(false), 0x6982);
        expectSw("ADMIN_CHALLENGE -> 6985", vc.adminChallenge(), 0x6985);
        expectSw("VERIFY_PIN -> 6985", vc.verifyPin(Fixture.PIN), 0x6985);
        expectSw("UNBLOCK_PUK -> 6985", vc.unblockPuk(Fixture.PUK, Fixture.PIN), 0x6985);
        expectSw("INTERNAL_AUTH -> 6985", vc.internalAuth(random(32)), 0x6985);
        expectSw("LIST_SLOTS -> 6985", vc.listSlots(), 0x6985);
        expectSw("GEN_PASSWORD -> 6985", vc.genPassword(16, 0x0F), 0x6985);
        expectSw("ISSUE lại -> 6985", vc.issue(Fixture.CARD_ID, Fixture.PIN, Fixture.PUK, key, Fixture.RECOVERY_KEY), 0x6985);
        expectSw("GET_PUBKEY vẫn đọc được", vc.getPubKeyPart(2), 0x9000);
    }

    /** Challenge mới, ADMIN_AUTH với P1 = scope (phản hồi bằng adminKey, chỉ để kiểm P1). */
    static Resp vcAuthScope(VaultCard vc, byte[] key, int scope) throws Exception {
        byte[] ch = VaultCard.require(vc.adminChallenge()).data();
        return vc.adminAuth(adminResponse(key, ch), scope);
    }

    /** Challenge mới, phản hồi tính bằng khoá của phạm vi keyScope nhưng gửi kèm P1 = sentScope. */
    static Resp vcAuthMismatch(VaultCard vc, byte[] key, int keyScope, int sentScope) throws Exception {
        byte[] ch = VaultCard.require(vc.adminChallenge()).data();
        return vc.adminAuth(adminResponse(scopeKey(key, keyScope), ch), sentScope);
    }

    /** Lấy challenge mới rồi gửi phản hồi chỉ 15 byte. */
    static Resp vcAuthShort(VaultCard vc) throws Exception {
        VaultCard.require(vc.adminChallenge());
        return vc.adminAuth(new byte[15]);
    }
}
