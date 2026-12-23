// WebGL2 for the module: the other side of `Gl` in `gl.blood`.

import { imports, memory, text } from './load.js';

/** The stage of the layer being called, and its context. */
let on, gl;

const bytes = (at, len) => new Uint8Array(memory(), at >>> 0, len >>> 0);

/** A canvas's context, which the map shares, and what a layer has made in it. */
export class Stage {
  constructor() {
    /** Tiles' buffers, from their arrival until the GPU has them. */
    this.parcels = new Map();
    /** The workers they came from. */
    this.senders = new Map();
    /** None until `open`. */
    this.gl = undefined;
  }

  open(canvas) {
    this.gl = canvas.getContext('webgl2');
    if (!this.gl) throw Error('This browser has no WebGL2');
    /** Blending and masks of one target apart from the other's, where the browser has them. */
    this.apart = this.gl.getExtension('OES_draw_buffers_indexed');
    /** The targets printed on, a bit for each, while that is known to be what the context has set. */
    this.printed = undefined;
    // Now, before there are programs to wait for.
    const real = this.gl.getExtension('WEBGL_debug_renderer_info');
    /** The GPU's name. */
    this.name = this.gl.getParameter(real ? real.UNMASKED_RENDERER_WEBGL : this.gl.RENDERER) ?? 'unknown';
    /** Tells whether a program has linked without waiting for it. */
    this.parallel = this.gl.getExtension('KHR_parallel_shader_compile');
    /** Objects by the numbers the module knows them by. */
    this.names = [null];
    this.spare = [];
    /** A fence, null once it has been passed. */
    this.mark = undefined;
    /** Shaders of programs not yet looked at by `unlinked`. */
    this.shaders = new Map();
  }

  /** Make this the stage that calls act on. */
  enter() { on = this; gl = this.gl; }

  /** Before a frame: note the framebuffer the map draws into, and turn off what it may have on. */
  begin() {
    this.enter();
    this.names[0] = gl.getParameter(gl.FRAMEBUFFER_BINDING);
    gl.pixelStorei(gl.UNPACK_ALIGNMENT, 1);
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);
    gl.pixelStorei(gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL, false);
    for (const what of [gl.DEPTH_TEST, gl.STENCIL_TEST, gl.SCISSOR_TEST, gl.CULL_FACE]) gl.disable(what);
    gl.colorMask(true, true, true, true);
    this.printed = undefined;
    gl.clearColor(0, 0, 0, 0);
  }

  /** After a frame, drawn or not: put back what the map does not set again by itself. */
  end() {
    const { gl } = this;
    gl.bindFramebuffer(gl.FRAMEBUFFER, this.names[0]);
    this.names[0] = null;
    gl.colorMask(true, true, true, true);
    gl.bindVertexArray(null);
    gl.bindBuffer(gl.UNIFORM_BUFFER, null);
    gl.useProgram(null);
    gl.pixelStorei(gl.UNPACK_ALIGNMENT, 4);
  }

  /** Between the map's frames, `begin` and `end` change what it thinks is still set. Returns what puts that back. */
  borrow() {
    const { gl } = this;
    const buffer = gl.getParameter(gl.ARRAY_BUFFER_BINDING);
    const unit = gl.getParameter(gl.ACTIVE_TEXTURE), texture = gl.getParameter(gl.TEXTURE_BINDING_2D);
    const unpack = [gl.UNPACK_ALIGNMENT, gl.UNPACK_FLIP_Y_WEBGL, gl.UNPACK_PREMULTIPLY_ALPHA_WEBGL].map((name) => [name, gl.getParameter(name)]);
    return () => {
      gl.bindBuffer(gl.ARRAY_BUFFER, buffer);
      gl.activeTexture(unit);
      gl.bindTexture(gl.TEXTURE_2D, texture);
      for (const [name, value] of unpack) gl.pixelStorei(name, value);
    };
  }

  /** Whether the browser has got through what it was told up to the first call. Asking anything before that waits for it. */
  sent() {
    if (this.mark === undefined) {
      this.mark = this.gl.fenceSync(gl.SYNC_GPU_COMMANDS_COMPLETE, 0);
      this.gl.flush();
    }
    if (this.mark && gl.getSyncParameter(this.mark, gl.SYNC_STATUS) === gl.SIGNALED) {
      gl.deleteSync(this.mark);
      this.mark = null;
    }
    return !this.mark;
  }

  /**
   * Whether the programs made so far linked: undefined, or what the browser says of the first that did not. Each answer
   * waits for the GPU process, so this is for a moment when that has little to do.
   */
  unlinked() {
    const { gl } = this;
    let why;
    for (const [name, shaders] of this.shaders) {
      const program = this.names[name];
      if (!why && !gl.getProgramParameter(program, gl.LINK_STATUS) && !gl.isContextLost()) {
        why = [...shaders.map((s) => gl.getShaderInfoLog(s)), gl.getProgramInfoLog(program)].filter(Boolean).join('; ') || 'not linked';
      }
      for (const s of shaders) gl.deleteShader(s);
    }
    this.shaders.clear();
    return why;
  }

  keep(object) {
    const name = this.spare.pop() ?? this.names.length;
    this.names[name] = object;
    return name;
  }

  drop(name) {
    const object = this.names[name];
    if (!object) return;
    this.names[name] = null;
    this.spare.push(name);
    release(this.gl, object);
  }

  /** Take in a tile's buffer. */
  hold(parcel, bytes, sender) {
    this.parcels.set(parcel, bytes);
    this.senders.set(parcel, sender);
  }

  /** The GPU has the tile, or never will: its worker can have the buffer again. */
  letGo(parcel) {
    const bytes = this.parcels.get(parcel);
    if (bytes) this.senders.get(parcel).postMessage({ spare: bytes.buffer }, [bytes.buffer]);
    this.parcels.delete(parcel);
    this.senders.delete(parcel);
  }

  /** Give everything back. The context stays the map's. */
  close() {
    this.parcels.clear();
    this.senders.clear();
    if (!this.gl) return;
    for (const object of this.names) if (object) release(this.gl, object);
    this.names = [null];
    for (const shaders of this.shaders.values()) for (const s of shaders) this.gl.deleteShader(s);
    this.shaders.clear();
    if (this.mark) this.gl.deleteSync(this.mark);
  }
}

function release(gl, object) {
  if (object instanceof WebGLBuffer) gl.deleteBuffer(object);
  else if (object instanceof WebGLTexture) gl.deleteTexture(object);
  else if (object instanceof WebGLVertexArrayObject) gl.deleteVertexArray(object);
  else if (object instanceof WebGLRenderbuffer) gl.deleteRenderbuffer(object);
  else if (object instanceof WebGLFramebuffer) gl.deleteFramebuffer(object);
  else if (object instanceof WebGLProgram) gl.deleteProgram(object);
}

function shader(kind, at, len) {
  const made = gl.createShader(kind);
  gl.shaderSource(made, text(at, len));
  gl.compileShader(made);
  return made;
}

Object.assign(imports.env, {
  gl_lost: () => gl.isContextLost(),

  gl_new_buffer: () => on.keep(gl.createBuffer()),
  gl_bind_buffer: (target, buffer) => gl.bindBuffer(target, on.names[buffer]),
  gl_size_buffer: (target, len, usage) => gl.bufferData(target, len >>> 0, usage),
  gl_write_buffer: (target, offset, at, count, size) => gl.bufferSubData(target, offset, bytes(at, count * size)),
  gl_fill_buffer: (target, parcel, from, len, usage) => gl.bufferData(target, on.parcels.get(parcel), usage, from, len),
  gl_write_parcel: (target, offset, parcel, from, len) => gl.bufferSubData(target, offset, on.parcels.get(parcel), from, len),
  gl_drop_parcel: (parcel) => on.letGo(parcel),
  gl_aim_uniforms: (buffer, offset, len) => gl.bindBufferRange(gl.UNIFORM_BUFFER, 0, on.names[buffer], offset, len),

  gl_new_vertices: () => on.keep(gl.createVertexArray()),
  gl_bind_vertices: (vertices) => gl.bindVertexArray(on.names[vertices]),
  gl_whole_attribute(location, count, kind, stride, offset, divisor) {
    gl.enableVertexAttribArray(location);
    gl.vertexAttribIPointer(location, count, kind, stride, offset);
    gl.vertexAttribDivisor(location, divisor);
  },
  gl_float_attribute(location, count, stride, offset) {
    gl.enableVertexAttribArray(location);
    gl.vertexAttribPointer(location, count, gl.FLOAT, false, stride, offset);
  },

  gl_new_texture: () => on.keep(gl.createTexture()),
  gl_bind_texture(unit, target, texture) {
    gl.activeTexture(gl.TEXTURE0 + unit);
    gl.bindTexture(target, on.names[texture]);
  },
  gl_size_texture: (target, levels, format, width, height) => gl.texStorage2D(target, levels, format, width, height),
  gl_size_layers: (target, levels, format, width, height, layers) => gl.texStorage3D(target, levels, format, width, height, layers),
  gl_sample_texture(target, minify, magnify, wrap) {
    gl.texParameteri(target, gl.TEXTURE_MIN_FILTER, minify);
    gl.texParameteri(target, gl.TEXTURE_MAG_FILTER, magnify);
    gl.texParameteri(target, gl.TEXTURE_WRAP_S, wrap);
    gl.texParameteri(target, gl.TEXTURE_WRAP_T, wrap);
  },
  gl_write_texture: (y, width, rows, format, at, len) =>
    gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, y, width, rows, format, gl.UNSIGNED_BYTE, bytes(at, len)),
  gl_write_texture_parcel: (y, width, rows, format, parcel, from) =>
    gl.texSubImage2D(gl.TEXTURE_2D, 0, 0, y, width, rows, format, gl.UNSIGNED_BYTE, on.parcels.get(parcel), from),

  gl_new_canvas(samples, format, width, height) {
    const made = gl.createRenderbuffer();
    gl.bindRenderbuffer(gl.RENDERBUFFER, made);
    gl.renderbufferStorageMultisample(gl.RENDERBUFFER, samples, format, width, height);
    return on.keep(made);
  },
  gl_new_framebuffer: () => on.keep(gl.createFramebuffer()),
  gl_bind_framebuffer: (target, framebuffer) => gl.bindFramebuffer(target, on.names[framebuffer]),
  gl_attach_canvas: (slot, canvas) =>
    gl.framebufferRenderbuffer(gl.DRAW_FRAMEBUFFER, gl.COLOR_ATTACHMENT0 + slot, gl.RENDERBUFFER, on.names[canvas]),
  gl_attach_texture: (slot, texture) =>
    gl.framebufferTexture2D(gl.DRAW_FRAMEBUFFER, gl.COLOR_ATTACHMENT0 + slot, gl.TEXTURE_2D, on.names[texture], 0),
  gl_attach_layer: (slot, texture, level, layer) =>
    gl.framebufferTextureLayer(gl.DRAW_FRAMEBUFFER, gl.COLOR_ATTACHMENT0 + slot, on.names[texture], level, layer),
  gl_draw_to: (count) => gl.drawBuffers(Array.from({ length: count }, (_, i) => gl.COLOR_ATTACHMENT0 + i)),
  gl_resolve(slot, width, height) {
    gl.readBuffer(gl.COLOR_ATTACHMENT0 + slot);
    gl.blitFramebuffer(0, 0, width, height, 0, 0, width, height, gl.COLOR_BUFFER_BIT, gl.NEAREST);
  },
  gl_forget: (count) =>
    gl.invalidateFramebuffer(gl.READ_FRAMEBUFFER, Array.from({ length: count }, (_, i) => gl.COLOR_ATTACHMENT0 + i)),
  gl_read_pixels: (width, height, at, len) => gl.readPixels(0, 0, width, height, gl.RGBA, gl.UNSIGNED_BYTE, bytes(at, len)),

  gl_new_program(vertexAt, vertexLen, fragmentAt, fragmentLen) {
    const program = gl.createProgram();
    const shaders = [shader(gl.VERTEX_SHADER, vertexAt, vertexLen), shader(gl.FRAGMENT_SHADER, fragmentAt, fragmentLen)];
    for (const s of shaders) gl.attachShader(program, s);
    gl.linkProgram(program);
    const name = on.keep(program);
    on.shaders.set(name, shaders);
    return name;
  },
  gl_settled: (name) => on.parallel ? gl.getProgramParameter(on.names[name], on.parallel.COMPLETION_STATUS_KHR) : on.sent(),
  gl_use_program: (program) => gl.useProgram(on.names[program]),
  gl_aim_sampler: (program, at, len, unit) => gl.uniform1i(gl.getUniformLocation(on.names[program], text(at, len)), unit),

  gl_size_view: (width, height) => gl.viewport(0, 0, width, height),
  gl_clear: () => gl.clear(gl.COLOR_BUFFER_BIT),
  gl_blend(equation, from, to) {
    if (!equation) return gl.disable(gl.BLEND);
    gl.enable(gl.BLEND);
    gl.blendEquation(equation);
    gl.blendFunc(from, to);
    on.printed = undefined;
  },
  gl_blend_by: (equation) => gl.blendEquation(equation),
  gl_can_spare: () => !!on.apart,
  gl_print_on(...targets) {
    const printed = targets[0] | targets[1] << 1, { apart } = on;
    if (!apart || printed === on.printed) return;
    on.printed = printed;
    targets.forEach((t, i) => {
      apart.colorMaskiOES(i, !!t, !!t, !!t, !!t);
      if (t) apart.enableiOES(gl.BLEND, i);
      else apart.disableiOES(gl.BLEND, i);
    });
  },
  gl_write_on(name, low, high) { gl.uniform2f(gl.getUniformLocation(on.names[name], 'printed'), low, high); },
  gl_draw: (mode, first, count) => gl.drawArrays(mode, first, count),
  gl_draw_instances: (mode, count, instances) => gl.drawArraysInstanced(mode, 0, count, instances),
  gl_draw_indexed_instances: (count, kind, instances) => gl.drawElementsInstanced(gl.TRIANGLES, count, kind, 0, instances),
  gl_draw_indexed: (count, kind, offset) => gl.drawElements(gl.TRIANGLES, count, kind, offset),
  gl_drop: (name) => on.drop(name),
});
