import { useCallback, useEffect, useRef, useState } from 'react';

export type TimelineStop = { anchorId: string; label: string; short: string; unit: 'month' | 'day' | 'photo' };

export function MonthScrollbar({ stops }: { stops: TimelineStop[] }) {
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
  const lastJump = useRef<{ y: number; anchorId: string } | null>(null);
  const index = Math.min(preview ?? current, stops.length - 1);
  useEffect(() => {
    const anchors = stops.map(month => document.getElementById(month.anchorId));
    function trackScroll() {
      if (lastJump.current?.y === window.scrollY) {
        const selected = stops.findIndex(stop => stop.anchorId === lastJump.current?.anchorId);
        if (selected >= 0) { setCurrent(selected); return; }
      }
      lastJump.current = null;
      let low = 0, high = anchors.length;
      while (low < high) {
        const middle = Math.floor((low + high) / 2);
        if ((anchors[middle]?.getBoundingClientRect().top ?? Infinity) <= 16) low = middle + 1;
        else high = middle;
      }
      const atEnd = window.scrollY > 0 && window.scrollY + window.innerHeight >= document.documentElement.scrollHeight - 2;
      let current = Math.max(0, low - 1);
      if (!atEnd && stops[current]?.unit === 'photo') {
        const rowTop = anchors[current]?.getBoundingClientRect().top;
        while (current > 0 && anchors[current - 1]?.getBoundingClientRect().top === rowTop) current--;
      }
      setCurrent(atEnd ? stops.length - 1 : current);
    }
    trackScroll();
    function onScroll() { trackScroll(); reveal(); }
    window.addEventListener('scroll', onScroll, { passive: true });
    window.addEventListener('resize', trackScroll);
    return () => { window.removeEventListener('scroll', onScroll); window.removeEventListener('resize', trackScroll); };
  }, [stops, reveal]);
  const stop = stops[index]!;
  function stopAtPointer(input: HTMLInputElement, clientY: number) {
    const bounds = input.getBoundingClientRect();
    const fraction = Math.min(1, Math.max(0, (clientY - bounds.top) / bounds.height));
    return Math.round(fraction * (stops.length - 1));
  }
  function jump(next: number) {
    setCurrent(next);
    document.getElementById(stops[next]!.anchorId)?.scrollIntoView({ block: 'start', behavior: 'instant' });
    lastJump.current = { y: window.scrollY, anchorId: stops[next]!.anchorId };
  }
  return <aside className="month-scrollbar" data-visible={visible} aria-label="Timeline navigation">
    <span aria-hidden="true">{stops[0]!.short}</span>
    <input type="range" min={0} max={stops.length - 1} step={1} value={index} aria-label={`Scroll photos by ${stop.unit}`} aria-valuetext={stop.label}
      onPointerDown={event => {
        if (!event.isPrimary || event.button !== 0) return;
        event.preventDefault();
        event.currentTarget.focus({ preventScroll: true });
        scrubbing.current = true;
        event.currentTarget.setPointerCapture(event.pointerId);
        setPreview(stopAtPointer(event.currentTarget, event.clientY));
      }} onPointerMove={event => {
        if (event.isPrimary && scrubbing.current) setPreview(stopAtPointer(event.currentTarget, event.clientY));
      }} onKeyDown={event => {
        if (event.key !== 'Home' && event.key !== 'End') return;
        event.preventDefault();
        jump(event.key === 'Home' ? 0 : stops.length - 1);
      }} onChange={event => {
        if (!scrubbing.current) jump(Number(event.target.value));
      }} onPointerUp={event => {
        if (!event.isPrimary || !scrubbing.current) return;
        scrubbing.current = false; setPreview(null); jump(stopAtPointer(event.currentTarget, event.clientY));
      }} onLostPointerCapture={() => { scrubbing.current = false; setPreview(null); reveal(); }} />
    <span aria-hidden="true">{stops.at(-1)!.short}</span>
    <span className="month-readout" aria-hidden="true">{stop.label}</span>
  </aside>;
}
