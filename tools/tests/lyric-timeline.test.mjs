import test from 'node:test';
import assert from 'node:assert/strict';
import { LyricTimeline, sweepFractions, ActiveVocalSweepScheduler, computeInterludes } from '../../app/src/main/assets/web_player/lyric-timeline.mjs';

const lines = [
  {id:'p:0:v:0',groupId:'p:0',role:'primary',timeMs:1000,endMs:4000},
  {id:'p:0:v:1',groupId:'p:0',role:'background',timeMs:2000,endMs:3000},
];

test('overlapping vocals use half-open intervals across seeks', () => {
  const timeline = new LyricTimeline(lines);
  assert.deepEqual([1500,2500,3500,4500].map(ms => timeline.frameAt(ms).singing), [[0],[0,1],[0],[]]);
  assert.deepEqual(timeline.frameAt(3000).singing,[0]);
  assert.equal(timeline.frameAt(4500).focus,0);
  const overlap = structuredClone(timeline.frameAt(2500));
  timeline.frameAt(5000);
  timeline.frameAt(0);
  assert.deepEqual(timeline.frameAt(2500), overlap);
  assert.deepEqual(timeline.frameAt(1500).singing,[0]);
});

test('absolute random seeks match independent interval scan, including 80ms overlaps', () => {
  const source = Array.from({length:120},(_,i) => ({id:String(i),groupId:String(i),role:i%3?'primary':'background',timeMs:i*500,endMs:i*500+580}));
  const timeline = new LyricTimeline(source);
  const positions = Array.from({length: Math.ceil(61000 / 37)}, (_, i) => i * 37);
  let seed = 41;
  for (let i = positions.length - 1; i > 0; i--) {
    seed = Math.imul(seed, 1664525) + 1013904223 >>> 0;
    const j = seed % (i + 1);
    [positions[i], positions[j]] = [positions[j], positions[i]];
  }
  for (const ms of positions) {
    assert.deepEqual(timeline.frameAt(ms).singing,source.flatMap((v,i) => ms>=v.timeMs && ms<v.endMs?[i]:[]));
  }
});

test('sweep follows visual distance, preserves pauses, zero-duration instant reveal, and nullable timing', () => {
  assert.deepEqual(sweepFractions(100,500,300,[10,30]),[1,1/3]);
  assert.deepEqual(sweepFractions(100,500,0,[10,30]),[0,0]);
  assert.deepEqual(sweepFractions(null,500,300,[10,30]),[null,null]);
  assert.deepEqual(sweepFractions(100,500,600,[10,30]),[1,1]);
  assert.deepEqual(sweepFractions(18000,18000,17999,[10,20]),[0,0]);
  assert.deepEqual(sweepFractions(18000,18000,18000,[10,20]),[1,1]);
  assert.deepEqual(sweepFractions(18000,18000,20500,[10,20]),[1,1]);
});

test('active vocal scheduler updates only illuminated plus just-exited vocals on forward frames', () => {
  const scheduler = new ActiveVocalSweepScheduler();
  assert.deepEqual(scheduler.selectVocalsToUpdate([0], 1200), [0]);
  assert.deepEqual(scheduler.selectVocalsToUpdate([0], 1250), [0]);
  assert.deepEqual(scheduler.selectVocalsToUpdate([0, 1], 2100).sort((a, b) => a - b), [0, 1]);
  // Vocal 1 exits illuminated: updated once on transition, then dropped on steady frame
  assert.deepEqual(scheduler.selectVocalsToUpdate([0], 3900).sort((a, b) => a - b), [0, 1]);
  assert.deepEqual(scheduler.selectVocalsToUpdate([0], 3950), [0]);
});

test('active vocal scheduler resets all previously touched vocals on backward seek', () => {
  const scheduler = new ActiveVocalSweepScheduler();
  scheduler.selectVocalsToUpdate([0], 1000);
  scheduler.selectVocalsToUpdate([1], 5000);
  scheduler.selectVocalsToUpdate([2], 9000);
  // Seek backward from 9000ms to 1200ms: vocals 0, 1, 2 must all be updated to clear stale highlights
  const resetIndices = scheduler.selectVocalsToUpdate([0], 1200).sort((a, b) => a - b);
  assert.deepEqual(resetIndices, [0, 1, 2]);
  // Next forward frame only updates active vocal 0 again
  assert.deepEqual(scheduler.selectVocalsToUpdate([0], 1250), [0]);
});

test('custom LineHoldPolicy overrides default 800ms cross-group hold without affecting singing', () => {
  const twoGroups = [
    {id:'g0:v0',groupId:'g0',role:'primary',timeMs:1000,endMs:2000},
    {id:'g1:v0',groupId:'g1',role:'primary',timeMs:5000,endMs:6000},
  ];
  const defaultTl = new LyricTimeline(twoGroups);
  assert.deepEqual(defaultTl.frameAt(2500).held, [0]);
  assert.deepEqual(defaultTl.frameAt(2900).held, []);

  // Custom zero-hold policy dims immediately at singing end
  const noHoldTl = new LyricTimeline(twoGroups, 400, (_idx, _line, endMs) => endMs);
  assert.deepEqual(noHoldTl.frameAt(1500).singing, [0]);
  assert.deepEqual(noHoldTl.frameAt(2000).held, []);
  assert.deepEqual(noHoldTl.frameAt(2500).held, []);

  // Custom 1500ms hold policy extends held window cleanly
  const longHoldTl = new LyricTimeline(twoGroups, 400, (_idx, _line, endMs) => endMs + 1500);
  assert.deepEqual(longHoldTl.frameAt(3200).held, [0]);
  assert.deepEqual(longHoldTl.frameAt(3600).held, []);
});

test('numeric holdMs supports 0, -1 until next line, and real interlude clipping', () => {
  const shortGap = [
    {id:'g0:v0',groupId:'g0',role:'primary',timeMs:1000,endMs:2000,text:'Line 1'},
    {id:'g1:v0',groupId:'g1',role:'primary',timeMs:5000,endMs:6000,text:'Line 2'},
  ];
  const zeroHold = new LyricTimeline(shortGap, 400, 0);
  assert.deepEqual(zeroHold.frameAt(2000).held, []);

  const infiniteHold = new LyricTimeline(shortGap, 400, -1);
  assert.deepEqual(infiniteHold.frameAt(3500).held, [0]);
  assert.deepEqual(infiniteHold.frameAt(4599).held, [0]);
  assert.deepEqual(infiniteHold.frameAt(4600).held, []);
  assert.deepEqual(infiniteHold.frameAt(4600).visual, [1]);
  // Final line stays held to the end
  assert.deepEqual(infiniteHold.frameAt(25000).held, [1]);

  const withInterlude = [
    {id:'g0:v0',groupId:'g0',role:'primary',timeMs:1000,endMs:3000,text:'Before'},
    {id:'g1:v0',groupId:'g1',role:'primary',timeMs:11000,endMs:13000,text:'After'},
  ];
  assert.deepEqual(computeInterludes(withInterlude), [{ startMs: 3000, endMs: 11000, nextLineIndex: 1 }]);
  for (const holdMs of [800, -1]) {
    const tl = new LyricTimeline(withInterlude, 400, holdMs);
    assert.deepEqual(tl.frameAt(3000).held, []);
    assert.deepEqual(tl.frameAt(3000).singing, []);
  }

  const withBlank = [
    {id:'g0:v0',groupId:'g0',role:'primary',timeMs:1000,endMs:2000,text:'Line 1'},
    {id:'g1:v0',groupId:'g1',role:'primary',timeMs:2200,endMs:3000,text:'   '},
    {id:'g2:v0',groupId:'g2',role:'primary',timeMs:5000,endMs:6000,text:'Line 2'},
  ];
  const blankTl = new LyricTimeline(withBlank, 400, -1);
  assert.deepEqual(blankTl.frameAt(2500).singing, []);
  assert.deepEqual(blankTl.frameAt(2500).held, [0]);
});

test('invalid whole lines cannot start interludes or cut off holds', () => {
  const source = [
    { timeMs: 9000, endMs: 9000 },
    { timeMs: 9200, endMs: 9100 },
    { timeMs: 9400, endMs: 9600, text: '  ' },
    { timeMs: 9800, endMs: 10000 },
  ];
  assert.deepEqual(computeInterludes(source), [{ startMs: 0, endMs: 9800, nextLineIndex: 3 }]);
  const timeline = new LyricTimeline([{ timeMs: 7000, endMs: 8000 }, ...source], 400, -1);
  assert.deepEqual(timeline.frameAt(9399).held, [0]);
  assert.deepEqual(timeline.frameAt(9400).held, []);
  assert.deepEqual(timeline.frameAt(9800).singing, [4]);
});

test('holds skip same-group entries and respect tied visual starts in unordered input', () => {
  const source = [
    { groupId: 'a', timeMs: 3000, endMs: 3500 },
    { groupId: 'a', timeMs: 100, endMs: 500 },
    { groupId: 'b', timeMs: 300, endMs: 600 },
    { groupId: 'a', timeMs: 1500, endMs: 1800 },
    { groupId: 'c', timeMs: 3000, endMs: 3200 },
    { timeMs: 5000, endMs: 5300 },
  ];
  const timeline = new LyricTimeline(source, 400, -1);
  assert.deepEqual(timeline.frameAt(1099).held, [1, 2]);
  assert.deepEqual(timeline.frameAt(1100).held, [1]);
  assert.deepEqual(timeline.frameAt(2599).held, [1, 3]);
  assert.deepEqual(timeline.frameAt(2600).held, []);
  assert.deepEqual(timeline.frameAt(4599).held, [4, 0]);
  assert.deepEqual(timeline.frameAt(4600).held, []);
});

test('building default holds does not rescan all text for each line', () => {
  function textReads(count) {
    let reads = 0;
    const source = Array.from({ length: count }, (_, index) => ({
      timeMs: index * 500,
      endMs: index * 500 + 480,
      get text() { reads++; return 'line'; },
    }));
    new LyricTimeline(source);
    return reads;
  }
  const small = textReads(100);
  assert.ok(textReads(400) <= 5 * small);
});

test('a custom hold policy receives original indices in input order', () => {
  const source = [
    { timeMs: 3000, endMs: 4000 },
    { timeMs: 2000, endMs: 2500, text: ' ' },
    { timeMs: 1000, endMs: 1500 },
  ];
  const seen = [];
  new LyricTimeline(source, 400, (index, line, endMs, input, starts) => {
    seen.push([index, line.timeMs, input.length, starts[index]]);
    return endMs;
  });
  assert.deepEqual(seen, [[0, 3000, 3, 2600], [2, 1000, 3, 600]]);
});
