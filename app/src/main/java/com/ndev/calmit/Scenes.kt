package com.ndev.calmit

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RenderNode
import android.graphics.RuntimeShader
import androidx.annotation.RequiresApi

/**
 * The moving backgrounds: a glowing horizon, folded silk, and northern lights. All use the song's
 * two colours and react to the music. Drawn at half size, then enlarged, to save battery.
 */
@RequiresApi(33)
class Scenes {
    private val shaders = arrayOf(HORIZON, SILK, AURORA).map { RuntimeShader(COMMON + it) }
    private val node = RenderNode("scene").apply { setUseCompositingLayer(true, null) }
    private val paint = Paint()

    /** Prepares one frame. [scene] is 0 horizon, 1 silk, 2 aurora. */
    fun record(
        scene: Int, width: Int, height: Int, time: Float, bass: Float, strength: Float,
        bands: FloatArray, colors: IntArray
    ) {
        val w = width / SHRINK
        val h = height / SHRINK
        val shader = shaders[scene]
        shader.setFloatUniform("size", w.toFloat(), h.toFloat())
        shader.setFloatUniform("time", time)
        shader.setFloatUniform("bass", bass)
        shader.setFloatUniform("strength", strength)
        shader.setFloatUniform("bands", bands)
        shader.setColorUniform("colorA", colors[0])
        shader.setColorUniform("colorB", colors[1])
        paint.shader = shader
        node.setPosition(0, 0, w, h)
        node.beginRecording().drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        node.endRecording()
    }

    fun draw(canvas: Canvas, width: Int, height: Int) {
        canvas.save()
        canvas.scale(width / (width / SHRINK).toFloat(), height / (height / SHRINK).toFloat())
        canvas.drawRenderNode(node)
        canvas.restore()
    }

    private companion object {
        const val SHRINK = 2

        const val COMMON = """
            uniform float2 size;
            uniform float time;
            uniform float bass;
            uniform float strength;
            uniform float bands[12];
            layout(color) uniform half4 colorA;
            layout(color) uniform half4 colorB;

            const float3 BASE = float3(0.031, 0.031, 0.043);

            float hash(float2 p) {
                float3 q = fract(float3(p.xyx) * 0.1031);
                q += dot(q, q.yzx + 33.33);
                return fract((q.x + q.y) * q.z);
            }
            float noise(float2 p) {
                float2 i = floor(p);
                float2 f = p - i;
                f = f * f * (3.0 - 2.0 * f);
                return mix(mix(hash(i), hash(i + float2(1, 0)), f.x),
                           mix(hash(i + float2(0, 1)), hash(i + float2(1, 1)), f.x), f.y);
            }
            float star(float2 p) {
                return hash(floor(p / 2.0) + 17.0) > 0.9996 ? 0.5 : 0.0;
            }
            half4 finish(float3 c, float2 p, float amount) {
                c += (hash(p + floor(mod(time * 12.0, 64.0)) * 7.0) - 0.5) * amount;
                return half4(half3(clamp(c, 0.0, 1.0)), 1.0);
            }
        """

        const val HORIZON = """
            half4 main(float2 p) {
                float2 uv = p / size.y;
                float3 a = float3(colorA.rgb);
                float3 b = float3(colorB.rgb);
                float cx = 0.5 * size.x / size.y + 0.10 * sin(time * 0.2);
                float d = length(float2(uv.x - cx, uv.y - 1.65)) - 1.05;
                float s = (uv.x - cx - 0.06) / 0.34;
                float side = exp(-s * s);
                float up = max(d, 0.0);
                float above = smoothstep(-0.001, 0.001, d);
                float power = strength * (0.85 + 0.5 * bass);
                float halo = exp(-up * (5.4 - 1.6 * bass)) * above;
                float glow = exp(-up * 17.0) * above;
                float rim = exp(-abs(d) * 150.0);
                float under = exp(min(d, 0.0) * 26.0) * (1.0 - above);
                float mist = 0.75 + 0.5 * noise(float2(uv.x * 3.0 + time * 0.1, uv.y * 4.0));
                float3 c = BASE;
                c += a * a * halo * (0.35 + 0.65 * side) * mist * 0.85 * power;
                c += b * glow * side * 0.95 * power;
                c += float3(1.0, 0.97, 0.93) * rim * pow(side, 1.6) * power;
                c += b * b * under * side * 0.40 * power;
                c += star(p) * smoothstep(0.03, 0.10, d) * strength;
                return finish(c, p, 0.03 + 0.14 * halo * side * power);
            }
        """

        const val SILK = """
            float cloth(float2 p) {
                float a = p.x * 0.93 + p.y * 0.26;
                float l = p.y * 0.93 - p.x * 0.26;
                float w = a * 3.6 + 0.42 * sin(l * 2.1 + time * 0.3)
                    + noise(float2(a * 1.7 + 3.0, l * 1.1 + time * 0.10))
                    + 0.30 * noise(float2(a * 5.0, l * 1.8 - time * 0.08));
                float f = sin(w * 3.1 + 0.8 * sin(w * 1.3));
                float g = sin(w * 7.3 + 2.2 * noise(float2(a * 3.0, l * 1.5)) + 1.0);
                return (1.0 - sqrt(f * f + 0.05)) * 0.50 + g * 0.10 + 0.22 * sin(w * 1.2 + 0.6);
            }
            half4 main(float2 p) {
                float2 uv = p / size.y;
                // Slope of the cloth, then light falling on it from the upper left.
                const float e = 0.003;
                float h = cloth(uv);
                float2 slope = float2(cloth(uv + float2(e, 0)) - h, cloth(uv + float2(0, e)) - h) / e;
                float3 n = normalize(float3(-slope * 0.13, 1.0));
                float3 light = normalize(float3(-0.50, -0.25, 0.83));
                float lit = clamp(dot(n, light) * 0.8 + 0.2, 0.0, 1.0);
                float shine = pow(clamp(dot(n, normalize(light + float3(0, 0, 1))), 0.0, 1.0), 26.0);
                float area = smoothstep(0.1, 0.9, noise(float2(uv.x * 2.4 + 5.0, uv.y * 1.7 - time * 0.08)));
                float3 tone = mix(float3(colorA.rgb), float3(colorB.rgb),
                    smoothstep(0.25, 0.75, noise(float2(uv.x * 2.2 + 9.0, uv.y * 1.6 + time * 0.05))));
                float power = strength * (0.85 + 0.45 * bass);
                float3 c = BASE;
                c += tone * tone * pow(lit, 2.6) * (0.30 + 0.80 * area) * 0.85 * power;
                c += mix(tone, float3(1.0), 0.4) * shine * (0.12 + 0.88 * area) * 0.42 * power;
                return finish(c, p, 0.045);
            }
        """

        const val AURORA = """
            float3 curtain(float2 uv, float music, float y0, float amp, float fall, float id, float weight) {
                float x = uv.x + 0.05 * noise(float2(uv.x * 5.0 + id, uv.y * 3.0 + time * 0.1));
                float edge = y0 + amp * sin(x * 5.2 + id + time * 0.22)
                    + amp * 0.55 * sin(x * 11.0 - id * 1.7 - time * 0.17)
                    - 0.18 * (x - 0.5 * size.x / size.y) - music * 0.05;
                float d = edge - uv.y;
                float ray = 0.45 + 0.75 * noise(float2(x * 26.0 + id * 9.0 + time * 0.25, uv.y * 1.1))
                    * (0.5 + noise(float2(x * 60.0 + id, 2.0 + time * 0.3)));
                float tall = fall * 1.7 / (1.0 + 1.6 * music);
                float g = d > 0.0 ? exp(-d * tall) : exp(d * 42.0);
                float reach = smoothstep(-0.1, 0.9, noise(float2(x * 2.4 + id * 3.0, time * 0.07 + id)) + 0.25);
                float3 tone = mix(float3(colorA.rgb), float3(colorB.rgb), clamp(d * 3.4, 0.0, 1.0));
                float power = weight * reach * ray * (0.75 + 0.9 * music);
                return tone * tone * g * 1.15 * power
                    + mix(tone, float3(1.0), 0.35) * exp(-abs(d) * 60.0) * 0.38 * power;
            }
            half4 main(float2 p) {
                float2 uv = p / size.y;
                // How loud the music is at this place: low notes left, high notes right.
                float place = p.x / size.x * 11.0;
                float music = 0.0;
                for (int i = 0; i < 12; i++) {
                    float k = place - float(i);
                    music += bands[i] * exp(-k * k * 1.1);
                }
                music = min(music * 0.7, 1.2);
                float3 c = BASE;
                c += curtain(uv, music, 0.56, 0.10, 3.4, 0.0, 1.00) * strength;
                c += curtain(uv, music, 0.42, 0.11, 4.6, 2.1, 0.75) * strength;
                c += curtain(uv, music, 0.68, 0.07, 5.5, 4.0, 0.50) * strength;
                c += star(p) * strength;
                return finish(c, p, 0.03 + 0.09 * (c.r + c.g + c.b) / 3.0);
            }
        """
    }
}
