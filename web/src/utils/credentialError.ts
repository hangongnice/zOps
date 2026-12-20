/**
 * 「凭据不可用」的识别与提示。
 *
 * <p>后端在密码解不开、或主机记录里根本没有口令时，统一回一句
 * 「无法解密…重新填写密码」或「这台主机没有可用的登录口令」。
 * 这句话本身没错，但对使用者来说还是不知道点哪里 —— 各个页面
 * 都应该给出同一句可操作的话，并附上跳到主机编辑的入口。
 *
 * <p>识别放在这里而不是各页面各写一遍：后端换文案时只改一个地方。
 */
const CREDENTIAL_PATTERNS = [
  /没有可用的登录口令/,
  /无法解密这台主机保存的密码/,
  /重新填写密码/,
  /没有可用的登录口令|口令不可用/,
]

/** 这句话是不是在说「该主机保存的密码不可用」。 */
export function isCredentialError(message?: string | null): boolean {
  if (!message) return false
  return CREDENTIAL_PATTERNS.some((p) => p.test(message))
}

/** 给用户看的、能照着做的一句话。 */
export const CREDENTIAL_FIX_HINT =
  '该主机保存的密码无法解密（可能是加密密钥已更换或记录被修改）。请在「主机管理」中编辑该主机，重新填写密码并保存。'
