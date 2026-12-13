/** 编译并链接一个 WebGL 程序；失败返回 null，由调用方退回无 WebGL 的效果。 */
export function createProgram(gl: WebGLRenderingContext, vert: string, frag: string): WebGLProgram | null {
  const program = gl.createProgram()
  if (!program) return null
  for (const [type, source] of [[gl.VERTEX_SHADER, vert], [gl.FRAGMENT_SHADER, frag]] as const) {
    const shader = gl.createShader(type)
    if (!shader) return null
    gl.shaderSource(shader, source)
    gl.compileShader(shader)
    gl.attachShader(program, shader)
    if (!gl.getShaderParameter(shader, gl.COMPILE_STATUS) && !gl.isContextLost()) {
      console.warn('着色器编译失败', gl.getShaderInfoLog(shader))
    }
    gl.deleteShader(shader)
  }
  gl.linkProgram(program)
  return gl.getProgramParameter(program, gl.LINK_STATUS) ? program : null
}
