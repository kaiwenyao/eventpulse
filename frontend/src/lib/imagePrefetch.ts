/**
 * 悬停预取原图：鼠标停在卡片上（或键盘聚焦到卡片）说明大概率会点进详情，这时提前把
 * 详情页要用的原图拉进 HTTP 缓存，点进去就不用再等。
 *
 * 只做「意图明确」的预取：停留满一小段时间才开始，扫过整排卡片不会触发几十次下载；
 * 省流量 / 2G 下不预取——详情页有「缩略图先出、原图后到」的渐进显示兜底。
 */

const requested = new Set<string>()

interface NetworkInformation {
  saveData?: boolean
  effectiveType?: string
}

function connection(): NetworkInformation | undefined {
  return (navigator as Navigator & { connection?: NetworkInformation }).connection
}

/** 当前网络状况是否适合预取。没有 Network Information API 的浏览器一律视为可以。 */
export function shouldPrefetch(): boolean {
  const info = connection()
  if (!info) return true
  if (info.saveData) return false
  return !info.effectiveType?.includes('2g')
}

/** 开始下载一张图（只进缓存，不进 DOM）。同一地址在页面生命周期内只请求一次。 */
export function prefetchImage(url: string): void {
  if (!url || requested.has(url)) return
  requested.add(url)
  const image = new Image()
  image.src = url
}

/**
 * 悬停意图防抖：停留超过 delayMs 才真正预取。返回取消函数，移开 / 失焦时调用即可。
 */
export function schedulePrefetch(url: string, delayMs = 200): () => void {
  if (!url || requested.has(url) || !shouldPrefetch()) return () => {}
  const timer = window.setTimeout(() => prefetchImage(url), delayMs)
  return () => window.clearTimeout(timer)
}
