import { fireEvent, render } from '@testing-library/react'
import { afterEach, describe, expect, it, vi } from 'vitest'
import { CoverImage } from './CoverImage'

function imgs(container: HTMLElement) {
  return Array.from(container.querySelectorAll('img'))
}

function srcOf(img: Element) {
  return img.getAttribute('src')
}

/** 让所有 <img> 在创建时就「已加载」（naturalWidth > 0）或「已损坏」（naturalWidth = 0）。 */
function mockCachedImage(naturalWidth: number) {
  vi.spyOn(HTMLImageElement.prototype, 'complete', 'get').mockReturnValue(true)
  vi.spyOn(HTMLImageElement.prototype, 'naturalWidth', 'get').mockReturnValue(naturalWidth)
}

afterEach(() => {
  vi.restoreAllMocks()
})

describe('CoverImage (thumb mode: discovery / favourites cards)', () => {
  it('renders a lazy thumbnail with an empty alt', () => {
    const { container } = render(<CoverImage mode="thumb" thumbUrl="/api/media/images/1/thumb" fullUrl="/api/media/images/1" />)

    const [img] = imgs(container)
    expect(imgs(container)).toHaveLength(1)
    expect(srcOf(img)).toBe('/api/media/images/1/thumb')
    expect(img).toHaveAttribute('loading', 'lazy')
    expect(img).toHaveAttribute('decoding', 'async')
    expect(img).toHaveAttribute('alt', '')
  })

  it('uses the original when there is no thumbnail URL', () => {
    // 旧数据 / 第三方封面：后端不下发 coverThumbUrl，直接用 coverUrl。
    const { container } = render(<CoverImage mode="thumb" fullUrl="/api/media/images/1" />)

    expect(srcOf(imgs(container)[0])).toBe('/api/media/images/1')
  })

  it('falls back to the original when the thumbnail fails to load', () => {
    // WebP / 回填未完成：缩略图地址 404，卡片必须还能显示封面。
    const { container } = render(<CoverImage mode="thumb" thumbUrl="/t.jpg" fullUrl="/f.jpg" />)

    fireEvent.error(imgs(container)[0])

    expect(srcOf(imgs(container)[0])).toBe('/f.jpg')
  })

  it('hides the image when the original fails too, leaving the CSS placeholder', () => {
    const { container } = render(<CoverImage mode="thumb" thumbUrl="/t.jpg" fullUrl="/f.jpg" />)
    fireEvent.error(imgs(container)[0])
    fireEvent.error(imgs(container)[0])

    expect(imgs(container)).toHaveLength(0)
  })

  it('hides the image when it is the only URL and it fails', () => {
    const { container } = render(<CoverImage mode="thumb" fullUrl="/f.jpg" />)
    fireEvent.error(imgs(container)[0])

    expect(imgs(container)).toHaveLength(0)
  })

  it('renders nothing without any URL', () => {
    const { container } = render(<CoverImage mode="thumb" />)

    expect(imgs(container)).toHaveLength(0)
  })

  it('picks up a new URL instead of staying on a stale fallback', () => {
    // 表单预览换图：上一张的失败状态不能带到下一张。
    const { container, rerender } = render(<CoverImage mode="thumb" thumbUrl="/old-thumb.jpg" fullUrl="/old.jpg" />)
    fireEvent.error(imgs(container)[0])
    expect(srcOf(imgs(container)[0])).toBe('/old.jpg')

    rerender(<CoverImage mode="thumb" thumbUrl="/new-thumb.jpg" fullUrl="/new.jpg" />)

    expect(srcOf(imgs(container)[0])).toBe('/new-thumb.jpg')
  })
})

describe('CoverImage (progressive mode: event detail)', () => {
  it('shows the cached thumbnail first and fades the original in once it loads', () => {
    const { container } = render(<CoverImage mode="progressive" thumbUrl="/t.jpg" fullUrl="/f.jpg" />)

    const [thumb, full] = imgs(container)
    expect(srcOf(thumb)).toBe('/t.jpg')
    expect(srcOf(full)).toBe('/f.jpg')
    // 缩略图不懒加载：它在首屏，而且列表页已经缓存过。
    expect(thumb).not.toHaveAttribute('loading')
    expect(full).toHaveClass('cover-img-full')
    expect(full).not.toHaveClass('is-loaded')

    fireEvent.load(full)

    expect(full).toHaveClass('is-loaded')
  })

  it('keeps the thumbnail when the original fails', () => {
    const { container } = render(<CoverImage mode="progressive" thumbUrl="/t.jpg" fullUrl="/f.jpg" />)

    fireEvent.error(imgs(container)[1])

    expect(imgs(container)).toHaveLength(1)
    expect(srcOf(imgs(container)[0])).toBe('/t.jpg')
  })

  it('renders only the original when there is no thumbnail, fading in on load', () => {
    const { container } = render(<CoverImage mode="progressive" fullUrl="/f.jpg" />)

    const [only] = imgs(container)
    expect(imgs(container)).toHaveLength(1)
    expect(only).toHaveClass('cover-img-full')
    expect(only).not.toHaveClass('is-loaded')

    fireEvent.load(only)

    expect(only).toHaveClass('is-loaded')
  })

  it('treats an already-cached original as loaded', () => {
    // 悬停预取过的原图在挂载时就 complete：load 事件不会再触发，靠 complete 补判。
    mockCachedImage(1200)
    try {
      const { container } = render(<CoverImage mode="progressive" thumbUrl="/t.jpg" fullUrl="/f.jpg" />)

      expect(imgs(container)[1]).toHaveClass('is-loaded')
    } finally {
      vi.restoreAllMocks()
    }
  })

  it('treats a cached broken original as failed', () => {
    mockCachedImage(0)
    try {
      const { container } = render(<CoverImage mode="progressive" thumbUrl="/t.jpg" fullUrl="/f.jpg" />)

      expect(imgs(container)).toHaveLength(1)
      expect(srcOf(imgs(container)[0])).toBe('/t.jpg')
    } finally {
      vi.restoreAllMocks()
    }
  })

  it('renders nothing without any URL', () => {
    const { container } = render(<CoverImage mode="progressive" />)

    expect(imgs(container)).toHaveLength(0)
  })
})
