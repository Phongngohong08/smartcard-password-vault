import { useCallback, useEffect, useState } from 'react'
import { Link, useNavigate, useParams } from 'react-router-dom'
import { IconBan, IconLock, IconRefresh, IconShield, IconSpinner, IconUnlock } from '../components/Icons'
import LogTable from '../components/LogTable'
import { Alert, CardStateBadge, Field, Modal, PendingBadge, StatusBadge } from '../components/ui'
import { agent, AgentError, isInserted, useAgent } from '../lib/agent'
import { api, ApiError, type CardDetail } from '../lib/api'
import { fmtBytes, fmtDateTime, fmtRelative, PENDING_LABEL, randomPuk } from '../lib/format'

type Kind = 'lock' | 'unlock' | 'revoke'
const KIND_LABEL: Record<Kind, string> = { lock: 'Khoá thẻ', unlock: 'Mở khoá thẻ', revoke: 'Thu hồi thẻ' }

function errMsg(e: unknown): string {
  return e instanceof ApiError || e instanceof AgentError || e instanceof Error ? e.message : 'Lỗi không xác định'
}

export default function CardDetailPage() {
  const id = (useParams().id ?? '').toUpperCase()
  const navigate = useNavigate()
  const agentCtx = useAgent()
  const inserted = isInserted(agentCtx.card, id)
  const [d, setD] = useState<CardDetail | null>(null)
  const [error, setError] = useState<string | null>(null)
  const [notice, setNotice] = useState<{ tone: 'good' | 'warning' | 'critical'; text: string } | null>(null)
  const [busy, setBusy] = useState(false)
  const [confirm, setConfirm] = useState<Kind | null>(null)
  const [recovering, setRecovering] = useState(false)
  /** PUK mới sau khi khôi phục: hiện một lần để giao cho chủ thẻ, không lưu ở đâu. */
  const [newPuk, setNewPuk] = useState<string | null>(null)
  // Trạng thái đọc TRỰC TIẾP từ thẻ đang cắm (không dùng card_state trong CSDL vì có thể đã cũ).
  const liveState = inserted ? agentCtx.card?.stateName : undefined
  const needsRecovery = liveState === 'PIN_BLOCKED' || liveState === 'PUK_BLOCKED'

  const load = useCallback(async () => {
    try {
      setD(await api.card(id))
      setError(null)
    } catch (e) {
      setError(errMsg(e))
    }
  }, [id])

  useEffect(() => {
    void load()
  }, [load])

  async function withBusy(fn: () => Promise<void>) {
    setBusy(true)
    setNotice(null)
    agentCtx.setBusy(true)
    try {
      await fn()
    } catch (e) {
      setNotice({ tone: 'critical', text: errMsg(e) })
    } finally {
      setBusy(false)
      agentCtx.setBusy(false)
      void agentCtx.refresh()
      void load()
    }
  }

  // Khoá / mở khoá / thu hồi: thẻ đang cắm thì làm trên thẻ trước, rồi mới cập nhật CSDL.
  const doAction = (kind: Kind, reason: string) =>
    withBusy(async () => {
      setConfirm(null)
      if (inserted) await agent.admin(id, kind.toUpperCase() as 'LOCK' | 'UNLOCK' | 'REVOKE')
      const card = await api.cardAction(id, kind, inserted, reason || undefined)
      setNotice(inserted
        ? { tone: 'good', text: `${KIND_LABEL[kind]}: đã thực hiện trên thẻ và cập nhật CSDL.` }
        : { tone: 'warning', text: `${KIND_LABEL[kind]}: đã cập nhật CSDL. ${PENDING_LABEL[card.pendingAction] || 'Không cần đồng bộ'} - sẽ thực hiện khi thẻ kết nối lần sau.` })
    })

  // Kiểm tra thẻ thật / giả: server sinh challenge, thẻ ký, server kiểm bằng khoá công khai đã lưu.
  const checkRsa = () =>
    withBusy(async () => {
      const ch = await api.challenge(id)
      const sg = await agent.sign(ch.challenge)
      try {
        await api.verify(id, ch.challenge, sg.signature)
        setNotice({ tone: 'good', text: 'Thẻ thật: chữ ký khớp khoá công khai trong CSDL.' })
      } catch (e) {
        if (e instanceof ApiError && e.code === 'BAD_SIGNATURE') {
          setNotice({ tone: 'critical', text: 'THẺ GIẢ: chữ ký không khớp khoá công khai đã lưu cho mã thẻ này.' })
        } else if (e instanceof ApiError && (e.code === 'CARD_LOCKED' || e.code === 'CARD_REVOKED')) {
          setNotice({ tone: 'warning', text: `Chữ ký hợp lệ (thẻ thật), nhưng ${e.message.toLowerCase()}.` })
        } else throw e
      }
    })

  const activate = () =>
    withBusy(async () => {
      const ch = await api.challenge(id)
      const sg = await agent.sign(ch.challenge)
      await api.activate(id, ch.challenge, sg.signature)
      setNotice({ tone: 'good', text: 'Đã kích hoạt thẻ.' })
    })

  // Khôi phục khi chủ thẻ quên cả PIN lẫn PUK: agent xin blob khôi phục từ server, xác thực admin trên thẻ
  // rồi gửi ADMIN_RECOVER. Xong mới báo server để cập nhật trạng thái và ghi nhật ký.
  const doRecover = (pin: string, puk: string, reason: string) =>
    withBusy(async () => {
      setRecovering(false)
      setNewPuk(null)
      await agent.recover(id, pin, puk, reason)
      // Thẻ đã đổi PUK: hiện PUK ngay, kể cả khi bước báo server phía dưới lỗi, để không mất PUK.
      setNewPuk(puk)
      try {
        await api.recovered(id, reason)
        setNotice({ tone: 'good', text: 'Đã khôi phục thẻ: PIN và PUK mới đã được ghi lên thẻ, dữ liệu trong két còn nguyên.' })
      } catch (e) {
        setNotice({ tone: 'warning', text: `Thẻ đã được khôi phục nhưng chưa cập nhật được CSDL: ${errMsg(e)}` })
      }
    })

  const removePending = () =>
    withBusy(async () => {
      await api.deletePending(id)
      navigate('/cards')
    })

  if (error) return <Alert tone="critical">{error}</Alert>
  if (!d) return <div className="muted">Đang tải...</div>
  const c = d.card

  return (
    <>
      <div className="page-head">
        <div>
          <div className="muted" style={{ fontSize: 13 }}><Link to="/cards">Thẻ</Link> / {c.cardId}</div>
          <h1 style={{ display: 'flex', gap: 10, alignItems: 'center', flexWrap: 'wrap' }}>
            <span className="mono" style={{ fontSize: 22 }}>{c.cardId}</span> {c.ownerName}
          </h1>
          <div className="btn-row" style={{ marginTop: 8 }}>
            <StatusBadge status={c.status} />
            <PendingBadge action={c.pendingAction} />
          </div>
        </div>
      </div>

      {notice && <Alert tone={notice.tone}>{notice.text}</Alert>}
      {newPuk && (
        <section className="panel">
          <h3>PUK mới của thẻ</h3>
          <div className="secret-box">{newPuk}</div>
          <p className="ink-2" style={{ marginTop: 10 }}>
            Giao PUK này cho chủ thẻ ngay bây giờ. Hệ thống <strong>không lưu PUK</strong>; đóng trang này là không xem lại được.
          </p>
          <button className="btn" onClick={() => setNewPuk(null)}>Đã giao PUK cho chủ thẻ</button>
        </section>
      )}

      <div className="grid grid-2" style={{ alignItems: 'start' }}>
        <section className="panel">
          <h2>Thông tin</h2>
          <dl className="kv">
            <dt>Chủ thẻ</dt><dd>{c.ownerName}</dd>
            <dt>Email</dt><dd>{c.ownerEmail ?? '—'}</dd>
            <dt>Số điện thoại</dt><dd>{c.ownerPhone ?? '—'}</dd>
            <dt>Ngày cấp</dt><dd>{fmtDateTime(c.issuedAt)}{c.issuedBy && <span className="muted"> · bởi {c.issuedBy}</span>}</dd>
            <dt>Lần cuối thấy</dt><dd>{fmtRelative(c.lastSeenAt)}</dd>
            {c.revokedAt && <><dt>Thu hồi lúc</dt><dd>{fmtDateTime(c.revokedAt)}</dd></>}
            {c.replacesCardId && <><dt>Thay cho thẻ</dt><dd><Link to={`/cards/${c.replacesCardId}`} className="mono">{c.replacesCardId}</Link></dd></>}
            {d.replacedBy && <><dt>Đã thay bằng</dt><dd><Link to={`/cards/${d.replacedBy}`} className="mono">{d.replacedBy}</Link></dd></>}
            <dt>Khoá công khai</dt>
            <dd>
              <span className="mono">RSA-2048 · {c.keyFingerprint}</span>
              <details><summary className="muted" style={{ cursor: 'pointer', fontSize: 12.5 }}>Xem modulus</summary>
                <code style={{ wordBreak: 'break-all', fontSize: 11 }}>{d.modulusHex}</code>
                <div className="muted" style={{ fontSize: 12 }}>Số mũ: {parseInt(d.exponentHex, 16)}</div>
              </details>
            </dd>
          </dl>
        </section>

        <section className="panel">
          <h2>Trạng thái và quản trị</h2>
          <dl className="kv" style={{ marginBottom: 14 }}>
            <dt>Trong CSDL</dt><dd><StatusBadge status={c.status} /></dd>
            <dt>Trên thẻ (lần cuối)</dt><dd><CardStateBadge state={c.cardState} /></dd>
            <dt>Đầu đọc</dt>
            <dd>{inserted ? <strong>Thẻ này đang cắm</strong> : <span className="muted">Thẻ không cắm</span>}</dd>
            {liveState && liveState !== c.cardState && (
              <><dt>Trên thẻ (đang cắm)</dt><dd><CardStateBadge state={liveState} /></dd></>
            )}
          </dl>
          {c.status === 'ACTIVE' && !inserted && (c.cardState === 'PUK_BLOCKED' || c.cardState === 'PIN_BLOCKED') && (
            <Alert tone="warning">
              Thẻ báo {c.cardState === 'PUK_BLOCKED' ? 'khoá PUK' : 'khoá PIN'}. Nếu chủ thẻ quên cả PIN lẫn PUK, cắm thẻ vào đầu đọc
              để khôi phục (dữ liệu không mất).
            </Alert>
          )}
          {c.status !== 'PENDING' && c.status !== 'REVOKED' && (
            <Alert tone="info">
              {inserted
                ? 'Thẻ đang cắm: thao tác được ghi lên thẻ (xác thực admin bằng challenge-response) rồi cập nhật CSDL.'
                : 'Thẻ không cắm: chỉ cập nhật CSDL, thẻ bị từ chối ngay ở lần kết nối sau và thao tác được ghi lên thẻ khi đó.'}
            </Alert>
          )}
          <div className="btn-row">
            {c.status === 'ACTIVE' && (
              <button className="btn" disabled={busy} onClick={() => setConfirm('lock')}><IconLock size={16} /> Khoá thẻ</button>
            )}
            {c.status === 'LOCKED' && (
              <button className="btn" disabled={busy} onClick={() => setConfirm('unlock')}><IconUnlock size={16} /> Mở khoá</button>
            )}
            {(c.status === 'ACTIVE' || c.status === 'LOCKED') && (
              <button className="btn btn-danger" disabled={busy} onClick={() => setConfirm('revoke')}><IconBan size={16} /> Thu hồi</button>
            )}
            {inserted && c.status !== 'PENDING' && (
              <button className="btn" disabled={busy} onClick={checkRsa}><IconShield size={16} /> Kiểm tra thẻ thật/giả</button>
            )}
            {c.status === 'ACTIVE' && needsRecovery && (
              <button className="btn btn-primary" disabled={busy} onClick={() => setRecovering(true)}>
                <IconRefresh size={16} /> Khôi phục PIN và PUK
              </button>
            )}
            {c.status === 'PENDING' && inserted && (
              <button className="btn btn-primary" disabled={busy} onClick={activate}>Hoàn tất kích hoạt</button>
            )}
            {c.status === 'PENDING' && (
              <button className="btn" disabled={busy} onClick={removePending}>Xoá bản ghi chờ</button>
            )}
            {busy && <IconSpinner />}
          </div>
          {c.status === 'REVOKED' && <p className="muted" style={{ marginTop: 10 }}>Thẻ đã thu hồi vĩnh viễn.</p>}
        </section>
      </div>

      <section className="panel" style={{ marginTop: 16 }}>
        <h2>Bản sao lưu két</h2>
        {d.backups.length === 0 ? (
          <div className="empty">Chưa có bản sao lưu</div>
        ) : (
          <table>
            <thead><tr><th>Thời gian</th><th className="num">Số bản ghi</th><th className="num">Dung lượng</th></tr></thead>
            <tbody>
              {d.backups.map((b) => (
                <tr key={b.id}><td>{fmtDateTime(b.createdAt)}</td><td className="num">{b.entries}</td><td className="num">{fmtBytes(b.size)}</td></tr>
              ))}
            </tbody>
          </table>
        )}
        <p className="muted" style={{ fontSize: 12.5, marginTop: 8, marginBottom: 0 }}>
          Bản sao lưu được mã hoá trên thẻ bằng passphrase của chủ thẻ - admin không đọc được nội dung.
        </p>
      </section>

      <section className="panel">
        <div className="panel-head">
          <h2>Nhật ký gần đây</h2>
          <Link to={`/logs?cardId=${c.cardId}`}>Xem tất cả</Link>
        </div>
        <LogTable logs={d.logs} showCard={false} />
      </section>

      {confirm && (
        <ConfirmDialog kind={confirm} cardId={c.cardId} onCard={inserted} onCancel={() => setConfirm(null)} onConfirm={(r) => doAction(confirm, r)} />
      )}
      {recovering && (
        <RecoverDialog cardId={c.cardId} ownerName={c.ownerName} onCancel={() => setRecovering(false)} onConfirm={doRecover} />
      )}
    </>
  )
}

function ConfirmDialog({ kind, cardId, onCard, onCancel, onConfirm }: {
  kind: Kind; cardId: string; onCard: boolean; onCancel: () => void; onConfirm: (reason: string) => void
}) {
  const [reason, setReason] = useState('')
  const [typed, setTyped] = useState('')
  const revoke = kind === 'revoke'
  const ok = !revoke || (typed.trim().toUpperCase() === cardId && reason.trim().length > 0)
  return (
    <Modal title={`${KIND_LABEL[kind]} ${cardId}?`} onClose={onCancel}>
      {revoke && (
        <Alert tone="critical">
          Thu hồi là <strong>vĩnh viễn</strong>: thẻ xoá Master Key nên dữ liệu trên thẻ không giải mã được nữa. Chủ thẻ cần thẻ mới
          và khôi phục từ bản sao lưu.
        </Alert>
      )}
      <p className="ink-2">
        {onCard ? 'Thao tác sẽ được ghi lên thẻ đang cắm.' : 'Thẻ không cắm: chỉ cập nhật CSDL, đồng bộ lên thẻ ở lần kết nối sau.'}
      </p>
      <div className="grid" style={{ gap: 12 }}>
        <Field label={revoke ? 'Lý do (bắt buộc)' : 'Lý do (tuỳ chọn)'}>
          <input className="input" value={reason} onChange={(e) => setReason(e.target.value)} maxLength={120} placeholder="Ví dụ: chủ thẻ báo mất" />
        </Field>
        {revoke && (
          <Field label={`Gõ ${cardId} để xác nhận`}>
            <input className="input mono" value={typed} onChange={(e) => setTyped(e.target.value)} />
          </Field>
        )}
      </div>
      <div className="btn-row">
        <button className="btn" onClick={onCancel}>Huỷ</button>
        <button className={`btn ${revoke ? 'btn-danger' : 'btn-primary'}`} disabled={!ok} onClick={() => onConfirm(reason.trim())}>
          {KIND_LABEL[kind]}
        </button>
      </div>
    </Modal>
  )
}

/**
 * Khôi phục thẻ khi chủ thẻ quên cả PIN lẫn PUK. Ai có quyền này cộng thẻ trong tay là mở được két,
 * nên bắt buộc xác nhận đã kiểm danh tính và ghi lý do (lý do đi vào nhật ký RECOVER_KEY, RECOVER).
 */
function RecoverDialog({ cardId, ownerName, onCancel, onConfirm }: {
  cardId: string; ownerName: string; onCancel: () => void; onConfirm: (pin: string, puk: string, reason: string) => void
}) {
  const [pin, setPin] = useState('')
  const [pin2, setPin2] = useState('')
  const [puk, setPuk] = useState(randomPuk)
  const [reason, setReason] = useState('')
  const [verified, setVerified] = useState(false)
  const pinErr = pin && !/^[\x20-\x7E]{6,12}$/.test(pin) ? '6-12 ký tự (chữ, số, ký hiệu không dấu)' : null
  const pin2Err = pin2 && pin2 !== pin ? 'Không khớp với PIN' : null
  const pukErr = !/^[0-9]{8}$/.test(puk) ? 'Đúng 8 chữ số' : null
  const ok = !!pin && !pinErr && pin2 === pin && !pukErr && reason.trim().length > 0 && verified
  return (
    <Modal title={`Khôi phục thẻ ${cardId}?`} onClose={onCancel}>
      <Alert tone="warning">
        Thẻ sẽ được đặt <strong>PIN và PUK mới</strong>, dữ liệu trong két giữ nguyên. Chỉ làm khi chủ thẻ có mặt và đã quên cả PIN lẫn PUK.
        Mỗi lần khôi phục đều được ghi nhật ký kèm tên admin và lý do.
      </Alert>
      <div className="grid" style={{ gap: 12 }}>
        <Field label="PIN mới (để chủ thẻ tự nhập)" error={pinErr}>
          <input className="input" type="password" value={pin} onChange={(e) => setPin(e.target.value)} maxLength={12} autoComplete="new-password" />
        </Field>
        <Field label="Nhập lại PIN mới" error={pin2Err}>
          <input className="input" type="password" value={pin2} onChange={(e) => setPin2(e.target.value)} maxLength={12} autoComplete="new-password" />
        </Field>
        <Field label="PUK mới" error={pukErr} hint="8 chữ số, hiện lại sau khi khôi phục để giao cho chủ thẻ">
          <div className="btn-row" style={{ flexWrap: 'nowrap' }}>
            <input className="input mono" value={puk} onChange={(e) => setPuk(e.target.value)} maxLength={8} inputMode="numeric" />
            <button type="button" className="btn" onClick={() => setPuk(randomPuk())}>Sinh ngẫu nhiên</button>
          </div>
        </Field>
        <Field label="Lý do (bắt buộc)">
          <input className="input" value={reason} onChange={(e) => setReason(e.target.value)} maxLength={120} placeholder="Ví dụ: chủ thẻ quên PIN và PUK, đã đối chiếu CCCD" />
        </Field>
        <label style={{ display: 'flex', gap: 8, alignItems: 'flex-start' }}>
          <input type="checkbox" checked={verified} onChange={(e) => setVerified(e.target.checked)} style={{ marginTop: 3 }} />
          <span>Tôi đã kiểm tra giấy tờ và xác nhận người có mặt đúng là chủ thẻ <strong>{ownerName}</strong>.</span>
        </label>
      </div>
      <div className="btn-row">
        <button className="btn" onClick={onCancel}>Huỷ</button>
        <button className="btn btn-primary" disabled={!ok} onClick={() => onConfirm(pin, puk, reason.trim())}>Khôi phục</button>
      </div>
    </Modal>
  )
}
