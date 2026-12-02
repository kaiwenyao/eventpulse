import { useRef } from 'react'
import { useTranslation } from 'react-i18next'
import { NavLink } from 'react-router-dom'
import { formatMoney, formatTime } from '../api'
import { schedulePrefetch } from '../lib/imagePrefetch'
import { EventVo } from '../types'
import { CoverImage } from './CoverImage'
import { CategoryPill, SoldBar } from '../ui/Badges'
import { ArrowRightIcon, ClockIcon } from '../ui/Icons'

/**
 * The discovery card: a cover, the facts stacked underneath, and a footer bar
 * carrying the price against the booking CTA. Every element is real data —
 * category, city, start time, and the sold-ratio meter — so the card is
 * scannable rather than decorative.
 *
 * The cover is the backend-provided thumbnail (lazy: off-screen cards download
 * nothing), not the multi-megabyte original. Hovering or focusing the card is a
 * strong signal that the visitor is about to open the detail page, so the
 * original is prefetched into the HTTP cache then — the detail cover appears
 * instantly instead of after a multi-MB download.
 */
export function EventTicket({ event }: { event: EventVo }) {
  const { t } = useTranslation()
  const cancelPrefetch = useRef<(() => void) | null>(null)

  function startPrefetch() {
    cancelPrefetch.current?.()
    cancelPrefetch.current = schedulePrefetch(event.coverUrl ?? '')
  }

  function stopPrefetch() {
    cancelPrefetch.current?.()
    cancelPrefetch.current = null
  }

  return (
    <NavLink
      to={`/events/${event.id}`}
      className="ticket"
      onMouseEnter={startPrefetch}
      onMouseLeave={stopPrefetch}
      onFocus={startPrefetch}
      onBlur={stopPrefetch}
    >
      <div className={`ticket-cover ${event.coverUrl ? '' : 'ticket-cover-empty'}`} aria-hidden>
        <CoverImage mode="thumb" thumbUrl={event.coverThumbUrl} fullUrl={event.coverUrl} />
      </div>
      <div className="ticket-main">
        <div className="ticket-head">
          <CategoryPill category={event.category} />
          <span className="ticket-city">{event.city}</span>
        </div>
        <h2 className="ticket-title">{event.title}</h2>
        {event.summary && <p className="ticket-summary">{event.summary}</p>}
        <p className="ticket-time">
          <ClockIcon />
          {formatTime(event.startsAt)}
        </p>
        <SoldBar sold={event.sold} capacity={event.capacity} />
      </div>
      <div className="ticket-stub">
        <span className="stub-price">{event.priceCents === 0 ? t('common.free') : formatMoney(event.priceCents)}</span>
        <span className="stub-caption">
          {t('events.book')}
          <ArrowRightIcon className="stub-arrow" />
        </span>
      </div>
    </NavLink>
  )
}
