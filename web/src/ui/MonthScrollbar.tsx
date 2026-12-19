import { useCallback, useEffect, useRef, useState } from 'react';

export type TimelineMonth = { firstDayId: string; label: string; year: number };

export function MonthScrollbar({ months }: { months: TimelineMonth[] }) {
  const [current, setCurrent] = useState(0);
  const [preview, setPreview] = useState<number | null>(null);
  const scrubbing = useRef(false);
  const [visible, setVisible] = useState(false);
  const idleTimer = useRef<number | undefined>(undefined);
  const reveal = useCallback(() => {
    setVisible(true);
    window.clearTimeout(idleTimer.current);
    idleTimer.current = window.setTimeout(() => { if (!scrubbing.current) setVisible(false); }, 1200);
  }, []);
  useEffect(() => () => window.clearTimeout(idleTimer.current), []);
  const jumpPosition = useRef<number | null>(null);
  const index = Math.min(preview ?? current, months.length - 1);
  useEffect(() => {
    const anchors = months.map(month => document.getElementById(month.firstDayId));
    jumpPosition.current = null;
    function trackScroll() {
      if (jumpPosition.current === window.scrollY) return;
      jumpPosition.current = null;
      let low = 0, high = anchors.length;
      while (low < high) {
        const middle = Math.floor((low + high) / 2);
        if ((anchors[middle]?.getBoundingClientRect().top ?? Infinity) <= 16) low = middle + 1;
        else high = middle;
      }
      const atEnd = window.scrollY > 0 && window.scrollY + window.innerHeight >= document.documentElement.scrollHeight - 2;
      setCurrent(atEnd ? months.length - 1 : Math.max(0, low - 1));
    }
    trackScroll();
    function onScroll() { trackScroll(); reveal(); }
    window.addEventListener('scroll', onScroll, { passive: true });
    window.addEventListener('resize', trackScroll);
    return () => { window.removeEventListener('scroll', onScroll); window.removeEventListener('resize', trackScroll); };
  }, [months, reveal]);
  const month = months[index]!;
  function jump(next: number) {
    setCurrent(next);
    document.getElementById(months[next]!.firstDayId)?.scrollIntoView({ block: 'start', behavior: 'instant' });
    jumpPosition.current = window.scrollY;
  }
  return <aside className="month-scrollbar" data-visible={visible} aria-label="Timeline navigation">
    <span aria-hidden="true">{months[0]!.year}</span>
    <input type="range" min={0} max={months.length - 1} step={1} value={index} aria-label="Scroll photos by month" aria-valuetext={month.label}
      onPointerDown={event => {
        if (!event.isPrimary || event.button !== 0) return;
        scrubbing.current = true;
        event.currentTarget.setPointerCapture(event.pointerId);
      }} onChange={event => {
        const next = Number(event.target.value);
        if (scrubbing.current) setPreview(next); else jump(next);
      }} onPointerUp={event => {
        if (!event.isPrimary || !scrubbing.current) return;
        scrubbing.current = false; setPreview(null); jump(Number(event.currentTarget.value));
      }} onLostPointerCapture={() => { scrubbing.current = false; setPreview(null); reveal(); }} />
    <span aria-hidden="true">{months.at(-1)!.year}</span>
    <span className="month-readout" aria-hidden="true">{month.label}</span>
  </aside>;
}
