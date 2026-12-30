// The opening SVG and exported canvas use the same record artwork.
export function stamp(teeth: number, inner: number, outer: number) {
  const points = Array.from({length: 2 * teeth}, (_, i) => {
    const angle = Math.PI * i / teeth
    const r = i % 2 ? inner : outer
    return Math.cos(angle) * r + " " + Math.sin(angle) * r
  })
  return "M" + points.join("L") + "Z"
}

export const grooves = Array.from({length: 10}, (_, i) => ({
  r: 155 + 9 * i, color: i % 3 ? "#423743" : "#746278",
}))
export const sunburst = stamp(19, 110, 151)
export const smile = "M-63 18 C-51 90 43 91 63 18 M-76 25l24-12 M52 14l23 12"
export const glints = [
  "M-200 -236Q-197 -166 -128 -161Q-197 -157 -200 -83Q-205 -157 -272 -161Q-204 -166 -200 -236",
  "M-237 57Q-234 97 -195 100Q-234 103 -237 143Q-241 103 -279 100Q-241 97 -237 57",
]
