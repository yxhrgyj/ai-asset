type Line = { kind: 'same' | 'add' | 'remove'; text: string }

// Common prefix/suffix avoid expanding ordinary edits in large documents.
export function diffLines(old: string, next: string): Line[] {
  if (old === next) return []
  const left = old ? old.split(/\r?\n/) : []
  const right = next ? next.split(/\r?\n/) : []
  while (left.length && right.length && left[left.length - 1] === right[right.length - 1]) {
    left.pop()
    right.pop()
  }
  let start = 0
  while (start < left.length && start < right.length && left[start] === right[start]) start++
  const a = left.slice(start), b = right.slice(start)
  if (a.length * b.length > 1_000_000) {
    return [...a.map(text => ({ kind: 'remove' as const, text })), ...b.map(text => ({ kind: 'add' as const, text }))]
  }
  const width = b.length + 1
  const lcs = new Uint32Array((a.length + 1) * width)
  for (let i = a.length - 1; i >= 0; i--) for (let j = b.length - 1; j >= 0; j--) {
    lcs[i * width + j] = a[i] === b[j] ? at(i+1, j+1) + 1 : Math.max(at(i+1,j), at(i,j+1))
  }
  function at(i: number, j: number) { return lcs[i * width + j] ?? 0 }
  const lines: Line[] = []
  let i = 0, j = 0
  while (i < a.length || j < b.length) {
    if (i < a.length && j < b.length && a[i] === b[j]) { lines.push({ kind: 'same', text: a[i++]! }); j++ }
    else if (i < a.length && (j === b.length || at(i+1,j) >= at(i,j+1))) lines.push({ kind: 'remove', text: a[i++]! })
    else lines.push({ kind: 'add', text: b[j++]! })
  }
  return lines
}
