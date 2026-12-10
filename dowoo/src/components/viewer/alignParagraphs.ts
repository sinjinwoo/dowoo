// 번역 문단마다 대응하는 원문을 글자 수 비율로 찾는다(Gale-Church식 동적 계획법).
// 순서대로만 짝지으면 모델이 문단을 하나 나누거나 합치거나, 원문에 남은 광고 줄을 빼고 번역하는 순간
// 그 뒤의 원문이 전부 한 칸씩 밀린다. 번역문 길이는 원문 길이에 거의 비례하므로, 길이가 가장 잘 맞는
// 대응(1:1, 원문 1:번역 2, 원문 2:번역 1, 한쪽에만 있는 문단)을 고르면 어긋남이 그 자리에서 끝난다.
// ponytail: 길이만 본다 - 짧은 대사가 연달아 나오는 구간에서는 가끔 한 칸 틀릴 수 있다.
// 더 정확해야 하면 문단 번호를 붙여 번역시키는 방식으로 바꿀 것.

const MERGE_PENALTY = 2.5
const SKIP_PENALTY = 5

/** 번역 문단 i에 대응하는 원문(여러 문단이면 줄바꿈으로 이어 붙임, 없으면 빈 문자열). */
export function alignParagraphs(originals: string[], translations: string[]): string[] {
  const n = originals.length
  const m = translations.length
  const result: string[] = new Array(m).fill('')
  if (n === 0 || m === 0) return result

  const a = originals.map((p) => p.length)
  const b = translations.map((p) => p.length)
  const ratio = b.reduce((s, x) => s + x, 0) / Math.max(1, a.reduce((s, x) => s + x, 0))
  const mismatch = (orig: number, trans: number) =>
    Math.abs(trans - ratio * orig) / Math.sqrt(ratio * orig + trans + 1)

  // cost[i][j]: 원문 앞 i개와 번역 앞 j개를 맞춘 최소 비용. move[i][j]: 거기로 온 (원문 수, 번역 수).
  const cost = Array.from({ length: n + 1 }, () => new Array<number>(m + 1).fill(Infinity))
  const move = Array.from({ length: n + 1 }, () => new Array<[number, number]>(m + 1))
  cost[0][0] = 0
  const moves: [number, number, (i: number, j: number) => number][] = [
    [1, 1, (i, j) => mismatch(a[i - 1], b[j - 1])],
    [1, 2, (i, j) => mismatch(a[i - 1], b[j - 2] + b[j - 1]) + MERGE_PENALTY],
    [2, 1, (i, j) => mismatch(a[i - 2] + a[i - 1], b[j - 1]) + MERGE_PENALTY],
    [1, 0, () => SKIP_PENALTY],
    [0, 1, () => SKIP_PENALTY],
  ]
  for (let i = 0; i <= n; i++) {
    for (let j = 0; j <= m; j++) {
      for (const [di, dj, stepCost] of moves) {
        if (i < di || j < dj || cost[i - di][j - dj] === Infinity) continue
        const c = cost[i - di][j - dj] + stepCost(i, j)
        if (c < cost[i][j]) {
          cost[i][j] = c
          move[i][j] = [di, dj]
        }
      }
    }
  }

  for (let i = n, j = m; i > 0 || j > 0; ) {
    const [di, dj] = move[i][j]
    const original = originals.slice(i - di, i).join('\n')
    for (let k = j - dj; k < j; k++) result[k] = original
    i -= di
    j -= dj
  }
  return result
}
