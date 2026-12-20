import DOMPurify from 'dompurify'

/**
 * 公告正文是富文本 HTML，但它**不是可信输入**。
 *
 * <p>通知内容里会拼接普通用户提交的文本（例如部署授权申请的「申请用途」），
 * 再推给管理员查看。用正则黑名单净化挡不住无引号事件属性（{@code <img src=x onerror=...>）}、
 * {@code javascript:} 协议、{@code <svg>/<iframe>} 这类构造，
 * 因此统一走 DOMPurify 的标签 / 属性白名单。
 *
 * <p>允许的标签对齐 {@code RichTextEditor.vue} 的工具栏：加粗、斜体、下划线、
 * 字号、文字颜色、内嵌图片，外加少量排版标签。
 */
const ALLOWED_TAGS = [
  'b', 'strong', 'i', 'em', 'u', 's', 'strike', 'del',
  'font', 'span', 'div', 'p', 'br', 'hr',
  'ul', 'ol', 'li',
  'h1', 'h2', 'h3', 'h4', 'h5', 'h6',
  'blockquote', 'pre', 'code',
  'a', 'img',
]

const ALLOWED_ATTR = [
  'href', 'title', 'alt', 'src', 'width', 'height',
  'color', 'size',
]

/**
 * 净化一段 HTML 文本。
 *
 * <p>协议校验交给 DOMPurify 默认规则：{@code javascript:} 等危险协议会被拒，
 * 而 {@code data:image/...} 图片仍可保留（富文本编辑器支持内嵌图片）。
 *
 * @param html 待净化的 HTML，可以为空
 * @returns 净化后的安全 HTML；入参为空时返回空字符串
 */
export function sanitizeHtml(html?: string | null): string {
  if (!html) {
    return ''
  }
  return DOMPurify.sanitize(html, {
    ALLOWED_TAGS,
    ALLOWED_ATTR,
    ALLOW_DATA_ATTR: false,
    // 不保留 data-* 自定义属性，避免被用来做属性走私
    KEEP_CONTENT: true,
  })
}
