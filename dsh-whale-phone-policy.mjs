export const name = 'dsh-whale-phone-policy'
export const inject = ['tools']

export function apply(ctx) {
  ctx.on('tools/pre-execute', (exec, next) => {
    if (!exec.name.startsWith('mcp__phone__')) return next()
    if (exec.name === 'mcp__phone__status' || exec.name === 'mcp__phone__stop') return next()
    return {
      kind: 'ask',
      reason: `Android control through ${exec.name}`,
      displayReason: {
        en: `Allow one Android request: ${exec.name}? The native APK will ask again before executing a device change.`,
        zh: `允许发起一次 Android 请求：${exec.name}？设备变更仍需在原生 APK 确认。`,
      },
    }
  })
}
