import { useCallback, useState } from 'react'

export type CoverMode = 'thumb' | 'progressive'

interface CoverImageProps {
  /** 列表尺寸的缩略图；没有时直接用原图。 */
  thumbUrl?: string
  /** 原图：缩略图加载失败时的兜底，详情页渐进显示的大图。 */
  fullUrl?: string
  mode: CoverMode
}

/**
 * 封面图。外层容器（.ticket-cover / .detail-cover）负责尺寸、底色和占位文案，这里只输出
 * `<img>`，两张图绝对定位叠放：
 * - `thumb`：发现页 / 收藏页卡片。懒加载（视口外不下载），缩略图加载失败回落原图，
 *   原图也失败则隐藏，留下 CSS 占位。
 * - `progressive`：详情页。先显示列表页已经缓存过的缩略图，原图加载完再淡入，没有灰块空窗。
 * 封面是装饰图（标题就在旁边），alt 留空。
 *
 * URL 变化时以 key 重挂内层组件，加载状态随之重置：表单预览换图不会停留在旧地址上。
 */
export function CoverImage({ thumbUrl, fullUrl, mode }: CoverImageProps) {
  const key = `${thumbUrl ?? ''}|${fullUrl ?? ''}`
  if (mode === 'progressive') {
    return <ProgressiveCover key={key} thumbUrl={thumbUrl} fullUrl={fullUrl} />
  }
  return <ThumbCover key={key} thumbUrl={thumbUrl} fullUrl={fullUrl} />
}

function ThumbCover({ thumbUrl, fullUrl }: { thumbUrl?: string; fullUrl?: string }) {
  const initial = thumbUrl || fullUrl
  const [fellBack, setFellBack] = useState(false)
  const [failed, setFailed] = useState(false)
  if (!initial || failed) return null
  const src = fellBack ? fullUrl : initial
  return (
    <img
      className="cover-img"
      src={src}
      alt=""
      loading="lazy"
      decoding="async"
      onError={() => {
        // 缩略图地址可能暂时不存在（WebP、回填未完成）：退回原图，不影响看到封面。
        if (fullUrl && src !== fullUrl) setFellBack(true)
        else setFailed(true)
      }}
    />
  )
}

function ProgressiveCover({ thumbUrl, fullUrl }: { thumbUrl?: string; fullUrl?: string }) {
  const [fullLoaded, setFullLoaded] = useState(false)
  const [fullFailed, setFullFailed] = useState(false)
  const hasThumb = Boolean(thumbUrl) && thumbUrl !== fullUrl
  const showFull = Boolean(fullUrl) && !fullFailed

  // 原图已在缓存里（例如悬停卡片时预取过）时，load 事件可能早于 React 挂上监听：
  // 挂载时按 complete 补判一次，否则原图会一直停在 opacity: 0。
  const checkCached = useCallback((img: HTMLImageElement | null) => {
    if (!img || !img.complete) return
    if (img.naturalWidth > 0) setFullLoaded(true)
    else setFullFailed(true)
  }, [])

  if (!thumbUrl && !fullUrl) return null
  return (
    <>
      {hasThumb && <img className="cover-img" src={thumbUrl} alt="" decoding="async" />}
      {showFull && (
        <img
          ref={checkCached}
          className={`cover-img cover-img-full${fullLoaded ? ' is-loaded' : ''}`}
          src={fullUrl}
          alt=""
          decoding="async"
          onLoad={() => setFullLoaded(true)}
          onError={() => setFullFailed(true)}
        />
      )}
    </>
  )
}
