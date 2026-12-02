import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { prefetchImage, schedulePrefetch, shouldPrefetch } from './imagePrefetch'

const requestedSrc: string[] = []

class FakeImage {
  set src(value: string) {
    requestedSrc.push(value)
  }
}

beforeEach(() => {
  requestedSrc.length = 0
  vi.useFakeTimers()
  vi.stubGlobal('Image', FakeImage)
})

afterEach(() => {
  vi.useRealTimers()
  vi.unstubAllGlobals()
  clearConnection()
})

function setConnection(value: object) {
  Object.defineProperty(navigator, 'connection', { value, configurable: true })
}

function clearConnection() {
  Object.defineProperty(navigator, 'connection', { value: undefined, configurable: true })
}

describe('prefetchImage', () => {
  it('requests an image outside the DOM, once per URL', () => {
    prefetchImage('/covers/1.jpg')
    prefetchImage('/covers/1.jpg')
    prefetchImage('/covers/2.jpg')

    expect(requestedSrc).toEqual(['/covers/1.jpg', '/covers/2.jpg'])
  })

  it('ignores empty URLs', () => {
    prefetchImage('')

    expect(requestedSrc).toEqual([])
  })
})

describe('schedulePrefetch', () => {
  it('waits until the pointer has stayed on the card before fetching', () => {
    schedulePrefetch('/covers/3.jpg')

    vi.advanceTimersByTime(199)
    expect(requestedSrc).toEqual([])

    vi.advanceTimersByTime(1)
    expect(requestedSrc).toEqual(['/covers/3.jpg'])
  })

  it('cancelling (pointer left before the delay) prevents the request', () => {
    const cancel = schedulePrefetch('/covers/4.jpg')

    cancel()
    vi.advanceTimersByTime(1000)

    expect(requestedSrc).toEqual([])
  })

  it('does not schedule a URL that was already requested', () => {
    prefetchImage('/covers/5.jpg')
    schedulePrefetch('/covers/5.jpg')
    vi.advanceTimersByTime(1000)

    expect(requestedSrc).toEqual(['/covers/5.jpg'])
  })

  it('does nothing without a URL', () => {
    const cancel = schedulePrefetch('')
    vi.advanceTimersByTime(1000)

    expect(requestedSrc).toEqual([])
    expect(() => cancel()).not.toThrow()
  })

  it('skips prefetching when the user asked to save data', () => {
    setConnection({ saveData: true, effectiveType: '4g' })

    schedulePrefetch('/covers/6.jpg')
    vi.advanceTimersByTime(1000)

    expect(requestedSrc).toEqual([])
  })

  it('skips prefetching on 2G connections', () => {
    setConnection({ effectiveType: 'slow-2g' })

    schedulePrefetch('/covers/7.jpg')
    vi.advanceTimersByTime(1000)

    expect(requestedSrc).toEqual([])
  })

  it('prefetches on faster connections and without the Network Information API', () => {
    setConnection({ saveData: false, effectiveType: '4g' })
    expect(shouldPrefetch()).toBe(true)
    clearConnection()
    expect(shouldPrefetch()).toBe(true)

    schedulePrefetch('/covers/8.jpg')
    vi.advanceTimersByTime(200)

    expect(requestedSrc).toEqual(['/covers/8.jpg'])
  })
})
