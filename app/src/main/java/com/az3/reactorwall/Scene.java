package com.az3.reactorwall;

import android.content.Context;
import android.graphics.Bitmap;
import android.opengl.GLUtils;
import android.opengl.GLES20;
import android.opengl.Matrix;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.util.Random;

/**
 * 场景渲染器：一套几何 + 四套外观，全部由 uStyle 在着色器里分支。
 *
 * <pre>
 * 渲染管线（每帧）：
 *   AudioHub.snapshotInto() 取 8 段能量
 *     → 逐段按时间常数缓动（起 0.07s / 落 0.42s，与帧率无关）
 *     → 组装 MVP（机位公式 + 点头 + 旋转）
 *     → 画背景辉光（只有香槟/古铜亮）
 *     → 画柱阵（顶点着色器按打包属性里的频段取高度，片元着色器按风格上色）
 *     → 画光环（冲击波）/ 尘埃 / 地面
 * </pre>
 *
 * 四种风格（uStyle）：
 * <pre>
 *   0 针状穹顶  细杆 + 顶端金尖，静音时矮桩呼吸，出声整根抬升成穹顶
 *   1 方块阶梯  粗柱按 uStep 量化成阶梯方块，顶面带金；行为与 0 共用同一条高度曲线
 *   2 香槟金柱林 细柱、镜面亮棱、柱顶暖光，配合背景同心光晕
 *   3 古铜金穹顶 柱根压进暗部，只有柱顶一圈暖橙光
 * </pre>
 *
 * 顶点属性布局（每柱 36 个顶点 = 6 面 × 2 三角 × 3 顶点，每顶点 7 float = 28 字节）：
 * <pre>
 *   aBase(2) 柱心 xz
 *   aMisc(3) x = 打包值(角落x + 2*角落y + 4*柱顶 + 8*面编号 + 48*棋盘奇偶)，y = 频段 0..7，z = 个体随机
 *   aSize2(2) 铺满时每格 x/z 的真实边长（普通档是 1）
 * </pre>
 * 打包前是 13 个 float（52 字节），铺满档一个 VBO 就要 33MB；打包后 17.7MB。
 * 编码在 {@link #v}，解码在 VS_PILLAR 开头，两边都是纯整数运算，不会掉精度。
 * 注意：所有着色器统一 highp，顶点/片元精度不一致会导致链接失败、整屏全黑（历史踩坑）。
 */
final class Scene {

    /** 立柱顶点着色器：8 段能量按频段取，算出柱高（体素风格再做阶梯量化）。 */
    private static final String VS_PILLAR =
            "uniform mat4 uMVP;\n" +
            "uniform float uB[8];\n" +
            "uniform float uSens;\n" +
            "uniform float uWidth;\n" +
            "uniform float uT;\n" +
            "uniform float uStyle;\n" +
            "uniform float uStep;\n" +
            "uniform float uFlip;\n" +
            "uniform float uRot;\n" +
            "uniform vec2 uSlide;\n" +     // 整片柱阵的平面位移：摇晃时被推走再被拉回
            "uniform vec4 uRip;\n" +        // 点击涟漪：xy = 圆心（未旋转世界坐标），z = 半径，w = 强度
            "uniform float uShrink;\n" +    // 0..1：蓄力/安静时整片往中心收，柱高一起压低
            "uniform float uBlast;\n" +     // 0..1：松手后的向外冲击（按半径平滑衰减）
            "uniform float uGridOn;\n" +    // >0.5 = 网格布局（方阵铺满），柱宽由 uGridCell 定
            "uniform vec2 uGridCell;\n" +   // 网格单个方格的宽 / 高，严丝合缝时不留缝
            "uniform vec3 uSpike[100];\n" +    // 尖刺：xy = 平面位置，z = 当前高度（只传在飞的，凑在前面）
            "uniform float uSpikeN;\n" +      // 实际在飞的根数：循环到这就 break，别空跑 100 次
            "uniform float uSpikeOn;\n" +    // >0.5 = 网格走「尖刺 / 纯尖刺」分布
            "uniform float uSpikeOnly;\n" +  // >0.5 = 纯尖刺：地面完全平，只有刺本身升降
            "uniform float uGridPlane;\n" + // >0.5 = 网格贴在屏幕平面（柱朝观众），否则躺在地面
            "uniform float uChk;\n" +      // >0.5 = 棋盘翻面（奇偶格反相起伏）
            "uniform float uScan;\n" +     // >0.5 = 雷达扫描线
            "uniform float uFlash;\n" +    // >0.5 = 踩点闪顶
            "attribute vec2 aBase;\n" +                 // 柱心平面坐标
            "attribute vec3 aMisc;\n" +                 // x=打包(角落/柱顶/法线/奇偶)  y=band  z=var
            "attribute vec2 aSize2;\n" +                // 铺满时每格的 x/z 实际边长（普通档是 1）
            "varying vec3 vN;\n" +
            "varying float vY;\n" +
            "varying float vH;\n" +
            "varying vec3 vW;\n" +
            "varying float vRip;\n" +
            "varying float vScan;\n" +
            "varying float vFlash;\n" +
            "void main(){\n" +
            // ---- 拆包：7 个 float 里还原出角落、柱顶、法线、棋盘奇偶 ----
            // aMisc.x = cx + 2*cy + 4*y + 8*face + 48*cell，全是整数，floor 拆不会掉精度
            "  float pk = aMisc.x;\n" +
            "  float fcell = floor(pk / 48.0);\n" +
            "  float r48 = pk - fcell * 48.0;\n" +
            "  float fface = floor(r48 / 8.0);\n" +
            "  float r8 = r48 - fface * 8.0;\n" +
            "  float fay = floor(r8 / 4.0);\n" +
            "  float r4 = r8 - fay * 4.0;\n" +
            "  float fky = floor(r4 / 2.0);\n" +
            "  float fkx = r4 - fky * 2.0;\n" +
            "  vec2 fcor = vec2(fkx, fky);\n" +         // 立方体角落 0/1
            "  vec3 fnrm = fface < 0.5 ? vec3(1.0, 0.0, 0.0)\n" +   // 面编号 → 法线，顺序同 CPU 的 v()
            "            : fface < 1.5 ? vec3(-1.0, 0.0, 0.0)\n" +
            "            : fface < 2.5 ? vec3(0.0, 0.0, 1.0)\n" +
            "            : fface < 3.5 ? vec3(0.0, 0.0, -1.0)\n" +
            "            : fface < 4.5 ? vec3(0.0, 1.0, 0.0)\n" +
            "            : vec3(0.0, -1.0, 0.0);\n" +
            "  float e = 0.0;\n" +
            // 「由外向内」在 CPU 建几何时就把 band 反过来了，这里只看圆盘那条抬升方向
            "  float b = uFlip > 0.5 ? (7.0 - aMisc.y) : aMisc.y;\n" +
            "  if (b < 0.5) e = uB[0];\n" +
            "  else if (b < 1.5) e = uB[1];\n" +
            "  else if (b < 2.5) e = uB[2];\n" +
            "  else if (b < 3.5) e = uB[3];\n" +
            "  else if (b < 4.5) e = uB[4];\n" +
            "  else if (b < 5.5) e = uB[5];\n" +
            "  else if (b < 6.5) e = uB[6];\n" +
            "  else e = uB[7];\n" +
            "  float g = pow(clamp(e * uSens, 0.0, 1.0), 0.90);\n" +
            "  e = g * (uStyle > 0.5 ? (0.62 + 0.38 * aMisc.z) : (0.93 + 0.07 * aMisc.z));\n" +
            "  float breath = 0.95 + 0.05 * sin(uT * 0.85 + b * 0.75);\n" +
            "  float h = (0.030 + e * 0.560) * breath;\n" +
            "  float vis = 1.0;\n" +
            // 两种风格共用同一条连续高度曲线：方块阶梯只是外形不同，行为跟针状穹顶一样
            "  h = mix(0.012, h, smoothstep(0.0, 0.05, e));\n" +
            "  float ripD = distance(aBase, uRip.xy);\n" +                 // 点到涟漪圆心的平面距离
            "  float ripW = uRip.z > 0.0 ? exp(-pow((ripD - uRip.z) * 5.5, 2.0)) * uRip.w : 0.0;\n" +
            "  h += ripW * 0.26;\n" +      // 静音贴地，出声连续抬升
            // 尖刺：每格取「离它最近那根尖刺」的贡献，横向按距离平方衰减 → 中心一根高、
            // 周围一圈矮，天然就是主尖刺带小方块的样子。涟漪在这一支里要补回来，否则被覆盖掉。
            "  if (uSpikeOn > 0.5) {\n" +
            "    float best = 0.0;\n" +
            "    for (int i = 0; i < 100; i++) {\n" +
            // 只遍历真正在飞的几根：铺满档 63 万个顶点，100 次空循环就是白烧 6300 万次迭代
            "      if (float(i) >= uSpikeN) break;\n" +
            "      vec3 sp = uSpike[i];\n" +
            "      if (sp.z <= 0.0) continue;\n" +     // 空槽直接跳过，省掉 exp
            "      float dd = distance(aBase, sp.xy);\n" +
            "      best = max(best, sp.z * exp(-dd * dd * 220.0));\n" +
            "    }\n" +
            "    h = uSpikeOnly > 0.5\n" +
            "        ? 0.012 + best + ripW * 0.26\n" +               // 纯尖刺：地面零起伏，只有刺在动
            "        : max(h * 0.60, 0.012 + best + ripW * 0.26);\n" +   // 尖刺：方阵压成 60%，还留一点呼吸
            "  }\n" +
            "  float scanA = 0.0;\n" +
            "  float flashA = 0.0;\n" +
            "  if (uGridOn > 0.5) {\n" +
            "    float beatL = pow(clamp(uB[0] * uSens, 0.0, 1.0), 0.85);\n" +
            "    if (uChk > 0.5 && uSpikeOn < 0.5) {\n" +
            "      float ph = sin(uT * 2.2);\n" +
            "      float dir = fcell > 0.5 ? -1.0 : 1.0;\n" +
            "      h += (0.055 + 0.080 * beatL) * max(0.0, ph * dir);\n" +
            "    }\n" +
            "    if (uScan > 0.5) {\n" +
            "      float ang = atan(aBase.y, aBase.x);\n" +
            "      float sd = abs(mod(ang - uT * 0.60 + 3.14159265, 6.2831853) - 3.14159265);\n" +
            "      scanA = exp(-sd * sd * 26.0);\n" +
            "      h += scanA * 0.075;\n" +
            "    }\n" +
            "    if (uFlash > 0.5) {\n" +
            "      flashA = smoothstep(0.34, 0.86, beatL) * step(aMisc.z, 0.62);\n" +
            "    }\n" +
            "  }\n" +
            "  float shrink = 1.0 - 0.20 * uShrink;\n" +          // 蓄力时柱阵往中心收
            "  vec2 bc = aBase * shrink;\n" +
            "  float rad = length(aBase);\n" +
            "  vec2 dir = normalize(aBase + vec2(0.0001, 0.0001));\n" +
            "  bc += dir * (uBlast * 0.55 * smoothstep(0.0, 1.4, rad) * (0.35 + 0.65 * fay));\n" +
            "  h *= (1.0 - 0.28 * uShrink);\n" +                  // 收拢时同时压低，幅度收紧，避免变成一块薄饼
            // 圆盘布局：柱宽是一个全局值；网格布局：柱宽等于格边长，铺满后是不留缝的方块墙
            "  vec2 cw = uGridOn > 0.5 ? uGridCell * vec2(aSize2.x, aSize2.y) : vec2(uWidth * vis, uWidth * vis);\n" +
            "  vec3 p = vec3(bc.x + fcor.x * cw.x, fay * h, bc.y + fcor.y * cw.y);\n" +
            "  vec3 nrm = fnrm;\n" +
            "  float hgt = p.y;\n" +        // 交换轴之前先记住柱身高，着色器要用它做颜色梯度
            "  if (uGridPlane > 0.5) { p = p.xzy; nrm = nrm.xzy; }\n" +   // 贴屏幕：y/z 互换，柱子朝观众
            "  float cr = cos(uRot), sr = sin(uRot);\n" +          // 整场绕中轴转：位置和法线一起转，高光才对
            "  p = vec3(p.x * cr - p.z * sr, p.y, p.x * sr + p.z * cr);\n" +
            "  p.xz += uSlide * (0.35 + 0.65 * fay);\n" +      // 底座动 35%、柱顶动 100%，被拖着走的感觉
            "  vec3 nr = vec3(nrm.x * cr - nrm.z * sr, nrm.y, nrm.x * sr + nrm.z * cr);\n" +
            "  vW = p; vN = nr; vY = fay; vH = hgt; vRip = ripW;\n" +
            "  vScan = scanA; vFlash = flashA;\n" +
            "  gl_Position = uMVP * vec4(p, 1.0);\n" +
            "}\n";

    /** 背景辉光：满屏一个径向暖光，香槟金/古铜金风格才亮起来。 */
    private static final String VS_BG =
            "attribute vec2 aPos;\n" +
            "varying vec2 vUv;\n" +
            "void main(){ vUv = aPos; gl_Position = vec4(aPos, 0.999, 1.0); }\n";

    private static final String FS_BG =
            "precision highp float;\n" +
            "varying vec2 vUv;\n" +
            "uniform float uStyle;\n" +
            "uniform float uAspect;\n" +
            "void main(){\n" +
            "  vec2 p = vec2(vUv.x * uAspect, vUv.y);\n" +
            "  float d = length(vec2(p.x * 0.72, p.y - 0.10));\n" +
            "  vec3 base = vec3(0.008, 0.012, 0.018);\n" +
            "  float g = exp(-d * d * 3.4);\n" +
            "  vec3 warm = uStyle > 2.5 ? vec3(0.62, 0.26, 0.07) : vec3(0.40, 0.26, 0.09);\n" +
            "  float amp = uStyle > 2.5 ? 0.62 : (uStyle > 1.5 ? 0.44 : 0.0);\n" +
            "  vec3 col = base + warm * g * amp;\n" +
            "  col *= mix(1.0, 0.45, smoothstep(-0.15, -1.0, vUv.y));\n" +
            "  gl_FragColor = vec4(col, 1.0);\n" +
            "}\n";

    /** 背景照片的顶点着色器与 BG 完全相同（全屏 NDC 四边形），片元只是采样纹理。 */
    private static final String FS_PHOTO =
            "precision highp float;\n" +
            "varying vec2 vUv;\n" +
            "uniform sampler2D uTex;\n" +
            "uniform vec2 uUvScale;\n" +     // 保持图片比例（center-crop）的 uv 缩放
            "uniform vec2 uUvOff;\n" +
            "uniform float uDim;\n" +        // 压暗系数：照片太亮会盖住柱子
            "void main(){\n" +
            "  vec2 uv = vUv * 0.5 + 0.5;\n" +
            "  uv = uv * uUvScale + uUvOff;\n" +
            "  vec3 c = texture2D(uTex, vec2(uv.x, 1.0 - uv.y)).rgb;\n" +   // 位图行序与 GL 相反，这里翻一下
            "  gl_FragColor = vec4(c * uDim, 1.0);\n" +
            "}\n";

    /** 立柱片元着色器：冷青杆身 + 钠黄尖端/分层，外加地面冲击波环。 */
    private static final String FS_PILLAR =
            "precision highp float;\n" +
            "varying vec3 vN;\n" +
            "varying float vY;\n" +
            "varying float vH;\n" +
            "varying vec3 vW;\n" +
            "varying float vRip;\n" +
            "varying float vScan;\n" +
            "varying float vFlash;\n" +
            "uniform vec3 uSodium;\n" +
            "uniform vec3 uLight;\n" +
            "uniform vec4 uRing;\n" +
            "uniform float uStyle;\n" +
            "uniform float uStep;\n" +
            "uniform float uHNorm;\n" +
            "uniform vec3 uEye;\n" +
            "uniform mat3 uHueMat;\n" +      // 色相旋转（列主序）
            "uniform float uSat;\n" +        // 饱和度，1.0 = 原样
            "uniform vec3 uGradA;\n" +       // 双色渐变：柱尖色
            "uniform vec3 uGradB;\n" +       // 双色渐变：柱底色
            "uniform float uGradOn;\n" +     // >0.5 走渐变，否则走色相旋转
            "uniform float uGrid;\n" +       // >0.5 网格布局：没有圆心，不做半径衰减
            "uniform float uSpikeOn;\n" +    // >0.5 = 尖刺档：改用 uRing4 环池
            "uniform float uFillGrid;\n" +   // >0.5 = 网格铺满：光环加增益，格子放大后不至于发灰
            "uniform float uFogN;\n" +       // 距离雾：起
            "uniform float uFogF;\n" +       // 距离雾：止（<=0.5 表示不开）
            "uniform vec4 uRing4[8];\n" +    // 每根刺一道环：(半径, 亮度, 圆心x, 圆心z)
            "void main(){\n" +
            "  float hgn = clamp(vH / uHNorm, 0.0, 1.0);\n" +
            "  float lit = max(dot(normalize(vN), uLight), 0.0);\n" +
            "  vec3 deep = vec3(0.015, 0.070, 0.100);\n" +
            "  vec3 cyan = vec3(0.100, 0.460, 0.560);\n" +
            "  vec3 col = mix(deep, cyan, hgn * 0.90) * (0.55 + 0.45 * lit);\n" +
            "  float sidew = 1.0 - abs(vN.y);\n" +
            "  float topw = max(vN.y, 0.0);\n" +
            "  if (uStyle < 0.5) {\n" +
            "    float tipw = smoothstep(0.74, 0.99, vY) * sidew;\n" +
            "    col = mix(col, uSodium * (0.45 + 0.85 * hgn), tipw);\n" +
            "    col = mix(col, vec3(0.020, 0.090, 0.115) * (0.60 + 0.80 * hgn), 0.45 * topw);\n" +
            "  } else if (uStyle < 1.5) {\n" +
            // 纯金黄实心柱：底深金、顶亮金，按面法线出明暗，再加一点高光做出金属感
            "    vec3 gold  = vec3(0.880, 0.650, 0.150);\n" +
            "    vec3 goldD = vec3(0.170, 0.095, 0.016);\n" +
            "    vec3 body = mix(goldD, gold, clamp(0.34 + 0.66 * vY, 0.0, 1.0));\n" +
            "    body *= (0.30 + 0.56 * lit);\n" +
            "    vec3 Vv = normalize(uEye - vW);\n" +
            "    vec3 Hh = normalize(Vv + uLight);\n" +
            "    float spec = pow(max(dot(normalize(vN), Hh), 0.0), 22.0) * 0.14;\n" +
            "    body += vec3(1.0, 0.930, 0.720) * spec;\n" +
            "    col = body;\n" +
            "    col = mix(col, gold * 1.02, topw);\n" +
            "    float rim = smoothstep(0.90, 0.995, vY) * sidew;\n" +
            "    col = mix(col, gold * 1.08, rim * 0.35);\n" +
            "  } else if (uStyle < 2.5) {\n" +
            // 香槟金：亮面金属，柱棱上一道细长镜面反光，像被灯带勾了边
            "    vec3 cA = vec3(0.965, 0.735, 0.300);\n" +
            "    vec3 cB = vec3(0.410, 0.265, 0.075);\n" +
            "    vec3 body = mix(cB, cA, clamp(0.28 + 0.72 * vY, 0.0, 1.0));\n" +
            "    body *= (0.34 + 0.56 * lit);\n" +
            "    vec3 Vv = normalize(uEye - vW);\n" +
            "    vec3 Hh = normalize(Vv + uLight);\n" +
            "    float fres = pow(1.0 - abs(dot(normalize(vN), Vv)), 2.0);\n" +
            "    body += vec3(1.0, 0.870, 0.540) * fres * 0.30 * sidew;\n" +
            "    body += vec3(1.0, 0.905, 0.620) * pow(max(dot(normalize(vN), Hh), 0.0), 64.0) * 0.35;\n" +
            "    col = body;\n" +
            "    col = mix(col, cA * 0.94, topw);\n" +
            "  } else {\n" +
            // 古铜金：柱根压进暗部，只留柱顶一圈暖光，像做旧的黄铜铸件
            "    vec3 cT = vec3(0.980, 0.560, 0.200);\n" +
            "    vec3 cB = vec3(0.085, 0.046, 0.018);\n" +
            "    vec3 body = mix(cB, vec3(0.520, 0.285, 0.110), clamp(0.16 + 0.84 * vY, 0.0, 1.0));\n" +
            "    body *= (0.30 + 0.46 * lit);\n" +
            "    float rimt = smoothstep(0.86, 0.995, vY) * sidew;\n" +
            "    body = mix(body, cT * 0.92, rimt * 0.62);\n" +
            "    col = body;\n" +
            "    col = mix(col, cT * 0.78, 0.58 * topw);\n" +
            "  }\n" +
            // 光环的圆心：尖刺档用 uRing.zw（那根刺的落点），其余情况一律回到世界原点
            "  vec2 rc = uSpikeOn > 0.5 ? uRing.zw : vec2(0.0);\n" +
            "  float dRing = length(vW.xz - rc);\n" +
            "  float d = uGrid > 0.5 ? 0.0 : dRing;\n" +           // 网格铺满时没有圆心，边缘淡出失效
            "  float ring = smoothstep(0.20, 0.0, abs(dRing - uRing.x)) * uRing.y;\n" +
            // 尖刺档：每根刺抬升时发一道环，8 道各自从自己的落点扩散，互不吞并
            "  if (uSpikeOn > 0.5) {\n" +
            "    ring = 0.0;\n" +
            "    for (int i = 0; i < 8; i++) {\n" +
            "      vec4 rr = uRing4[i];\n" +
            "      if (rr.y > 0.002) {\n" +
            "        float dd = length(vW.xz - rr.zw);\n" +
            "        ring = max(ring, smoothstep(0.20, 0.0, abs(dd - rr.x)) * rr.y);\n" +
            "      }\n" +
            "    }\n" +
            "  }\n" +
            "  col += uSodium * ring * (uStyle > 2.5 ? 0.85 : (uStyle > 1.5 ? 0.95 : (uStyle > 0.5 ? 1.15 : 2.2)))\n" +
            "         * (uFillGrid > 0.5 ? 1.8 : 1.0);\n" +
            "  col += uSodium * vRip * 0.75;\n" +     // 涟漪亮环
            "  col += vec3(0.38, 0.62, 0.72) * vScan * (0.40 + 0.60 * topw);\n" +
            "  col = mix(col, vec3(1.0, 0.965, 0.880), vFlash * (0.42 + 0.30 * topw));\n" +
            "  float edge = smoothstep(1.95, 0.65, d);\n" +
            "  float fadeK = uStyle > 2.5 ? 0.20 : (uStyle > 1.5 ? 0.24 : (uStyle > 0.5 ? 0.42 : 0.55));\n" +
            "  col = mix(col, vec3(0.014, 0.021, 0.030), (1.0 - edge) * fadeK);\n" +
            // 染色两条路互斥：
            // ① 双色渐变：vY 是沿柱身的 0..1 参数（0=柱根、1=柱尖），柱尖取 uGradA、
            //    柱根取 uGradB，明暗沿用原色亮度，所以体积感和光环叠加都还在。
            // ② 单色：色相旋转矩阵（CPU 端算好）+ 饱和度插值，uSat=1、单位阵时等于不改。
            "  if (uGradOn > 0.5) {\n" +
            "    float gm = smoothstep(0.04, 0.94, clamp(vY, 0.0, 1.0));\n" +
            "    vec3 g = mix(uGradB, uGradA, gm);\n" +
            "    float lg = clamp(dot(col, vec3(0.299, 0.587, 0.114)), 0.0, 1.0);\n" +
            "    col = g * (0.22 + 1.45 * lg);\n" +
            "    col = mix(col, g * 1.18, smoothstep(0.90, 1.0, vY) * 0.5);\n" +
            "  } else {\n" +
            "    col = uHueMat * col;\n" +
            "    col = mix(vec3(dot(col, vec3(0.299, 0.587, 0.114))), col, uSat);\n" +
            "  }\n" +
            // 铺满时的距离雾：越远越融进地面那层暗色，方阵的远边界就"望不到头"了
            "  if (uFogF > 0.5) {\n" +
            "    float fg = smoothstep(uFogN, uFogF, length(uEye - vW));\n" +
            "    col = mix(col, vec3(0.022, 0.048, 0.062), fg);\n" +   // 只在最外圈收进地面暗色，不留大片灰
            "  }\n" +
            "  gl_FragColor = vec4(col, 1.0);\n" +
            "}\n";

    private static final String VS_FLOOR =
            "uniform mat4 uMVP;\n" +
            "attribute vec2 aPos;\n" +
            "varying vec3 vW;\n" +
            "void main(){ vW = vec3(aPos.x, -0.006, aPos.y); gl_Position = uMVP * vec4(vW, 1.0); }\n";

    private static final String FS_FLOOR =
            "precision highp float;\n" +
            "varying vec3 vW;\n" +
            "uniform float uTime;\n" +
            "uniform float uFill;\n" +      // >0.5 = 铺满模式：出实心暗面，不要老底座那圈同心光
            "void main(){\n" +
            "  float d = length(vW.xz);\n" +
            "  vec3 col;\n" +
            "  if (uFill > 0.5) {\n" +
            "    col = vec3(0.013, 0.026, 0.036);\n" +
            "    col += vec3(0.008, 0.026, 0.036) * (1.0 - smoothstep(0.0, 7.0, d));\n" +
            "  } else {\n" +
            "    col = vec3(0.016, 0.024, 0.036);\n" +
            "    col += vec3(0.030, 0.085, 0.105) * (1.0 - smoothstep(0.0, 2.0, d)) * 0.8;\n" +
            "    float rings = 0.5 + 0.5 * sin(d * 20.0 - uTime * 0.5);\n" +
            "    col += vec3(0.020, 0.070, 0.090) * rings * (1.0 - smoothstep(0.9, 2.0, d)) * 0.35;\n" +
            "  }\n" +
            "  gl_FragColor = vec4(col, 1.0);\n" +
            "}\n";

    private static final String VS_DUST =
            "uniform mat4 uMVP;\n" +
            "uniform float uTime;\n" +
            "attribute vec3 aSeed;\n" +
            "void main(){\n" +
            "  float ph = fract(aSeed.z + uTime * 0.02);\n" +
            "  vec3 p = vec3(aSeed.x + sin(uTime * 0.4 + aSeed.z * 20.0) * 0.05, 0.05 + ph * 0.90, aSeed.y);\n" +
            "  gl_Position = uMVP * vec4(p, 1.0);\n" +
            "  gl_PointSize = 2.5 + 2.5 * (0.5 + 0.5 * sin(uTime * 0.8 + aSeed.z * 30.0));\n" +
            "}\n";

    private static final String FS_DUST =
            "precision highp float;\n" +
            "void main(){\n" +
            "  float r = length(gl_PointCoord - vec2(0.5));\n" +
            "  float a = smoothstep(0.5, 0.05, r) * 0.55;\n" +
            "  gl_FragColor = vec4(vec3(1.0, 0.70, 0.34) * a, a);\n" +
            "}\n";

    private static final boolean FLOOR_ON = false;   // 地面底盘：关
    /** 铺满时方阵铺到多远（以世界单位计，约等于斜俯 40° 时屏幕顶边落地的距离） */
    private static final float FILL_FAR = 9.0f;
    /** 铺满时坐标扭曲的中心斜率：0.38 表示"眼皮底下"格子大小只有等比摊开时的 38%，即接近手调密度 */
    private static final float FILL_NEAR = 0.38f;
    /** 铺满时允许的格子总数上限：再高显存和填充率都吃不住 */
    private static final int FILL_CELLS = 20000;
    /**
     * 每个顶点 7 个 float（28 字节）。原来一顶点 13 个 float（52 字节），改完 VBO 直接省 46%。
     * <pre>
     *   [0] base.x  [1] base.z            柱心平面坐标（同一个盒子的 36 个顶点重复 36 次）
     *   [2] packed  角落/柱顶/法线/奇偶 全塞进一个 0..95 的整数：
     *               packed = cx + 2*cy + 4*y + 8*face + 48*cell，各段混进制，互不串味
     *   [3] band    频段 0..7（可以是小数，着色器只做 <0.5/1.5 这类比较，够了）
     *   [4] var     个体随机 0.3..1.0
     *   [5] sizeX   [6] sizeZ             铺满时每格 x/z 的真实边长（普通档是 1）
     * </pre>
     * 打包能成立的关键：0..95 在 fp32 里是精确整数，floor 拆分不会掉精度。
     */
    private static final int STRIDE = 7;
    private static final float STEP = 0.055f;        // 体素风格每块高度
    /** 圈层数默认值。实际值由 Prefs.rings 决定，走 buildPillars 参数传入。 */
    private static final int RINGS_DEF = 17;

    private int progPillar, progFloor, progDust, progBg, progPhoto;

    private int aBase, aMisc, aSize2;   // 打包后的三个顶点属性（见上面 STRIDE 的注释）

    /** 几何上传用的小中转缓冲：一次只装 CHUNK_VERTS 个顶点，写满就 glBufferSubData 掉。
     *  以前是整块 ByteBuffer.allocateDirect（铺满档 20MB+），每建一次几何就扔一块这么大的垃圾，
     *  拉滑杆时 GC 根本追不上。现在中转缓冲固定 128KB，显存那块 VBO 只分配一次、之后原地覆盖。 */
    private static final int CHUNK_VERTS = 4096;
    private FloatBuffer chunk;
    private int chunkFill;        // 中转缓冲里已经写了多少个 float
    private int vboFloats;        // 已经上传到 VBO 的 float 个数（= 下一段的起始偏移）
    private int uMVP, uB, uSens, uWidth, uT, uSodium, uLight, uRing, uStyle, uStep, uHNorm, uFlip, uEye, uRot;
    private int uFogN, uFogF, uFillGrid;
    private int uChk, uScan, uFlash;   // 网格趣味：棋盘翻面 / 雷达扫描 / 踩点闪顶
    private int uSpike, uSpikeOn, uSpikeOnly, uSpikeN;
    /** 整场旋转角（弧度），由音频能量推进：出声才转，静音几乎停住 */
    private float rotAngle = 0f;
    private int uRip;
    private int uShrink;
    private int uBlast;
    /** 点击涟漪：cx, cz（未旋转坐标）, 半径, 强度；半径 < 0 表示没有 */
    private final float[] rip = {0f, 0f, -1f, 0f};

    // —— 蓄力 / 爆裂 / 安静收拢（UI 线程写、GL 线程读，跨线程的都用 volatile）——
    private volatile float parallaxTarget; // -0.5..0.5，桌面左右滑动的进度
    private float parallax;                // 平滑后的值，防止滑动时镜头跳
    private volatile boolean demo;         // 系统壁纸选择器里的预览态：没有音频，喂合成波形

    private volatile float chargeTarget;   // 按住 = 1，松手 = 0
    private volatile boolean blastKick;    // 松手那一帧置 true，draw 里换成冲量
    private float charge, calm, blast;     // 实际参与渲染的平滑值
    private float quietSec;                // 连续安静了多久（秒）
    private int uSlide;
    private float bob = 0f;          // 低频点头的镜头位移
    /** 摇晃：整片柱阵在平面内被推走再被弹簧拉回（像一堆球被晃到一边又滚回来） */
    private float slideX = 0f, slideZ = 0f, slideVX = 0f, slideVZ = 0f;
    private int bgVbo, aBgPos, bStyle, bAspect;

    // ---- 调色（色相旋转 + 饱和度）----
    private int uHueMat, uSat;
    private final float[] hueMat = new float[9];
    private int tintHue = -1;          // -1 表示还没算过
    private int tintSat = -1;

    // ---- 双色渐变（柱尖 A → 柱根 B）----
    // ---- 布局：0 = 圆盘（原样），1 = 网格方阵 ----
    private int layout = 0;            // 0 圆盘 1 网格
    private int gridView = 0;          // 网格视角：0 贴屏幕 / 1 躺地面 / 2 正上方俯视
    private boolean layoutDirty = false;
    /** 铺满全屏：柱子把整屏盖住、不露壁纸（圆盘与网格各存各的开关，进来的是当前布局那一档） */
    private boolean fillOn = false;
    /** 铺满时圆盘整盘外扩的倍数：柱阵同比放大，柱宽也乘同一个数，所以疏密不变 */
    private float fillK = 1f;
    private float gridHalfW = 1.2f, gridHalfH = 1.2f;
    private float gridCellW = 0.05f, gridCellH = 0.05f;
    private static final float GRID_GAP = 0.86f;   // 留缝默认值，实际值走 setGrid 下发
    // 网格只开放「形状」（缝隙）一项：柱数和占屏固定，按屏幕铺满，不跟圆盘的参数发生关系
    private static final int GRID_COUNT = 5000;
    private float gridGap = GRID_GAP;
    private int gridCount = GRID_COUNT;         // 格子总数
    private int gridRows = 0;                   // 纵深行数，0 = 自动推
    private float gridSize = 1.0f;              // 占屏（0.6~1.6）
    private float gridW = 1.0f;                 // 柱粗占格边长比例（0.3~1.0）
    private float gridRingPct = 1.0f;           // 网格光环亮度（0~1），和圆盘那套分开
    private int gridDist = 0;                   // 0 内→外 1 外→内 2 尖刺
    // ---- 尖刺系统参数（改这几个数就等于调手感，别在方法里另写死值）----
    private static final float SPIKE_FALL = 0.45f;        // 回落速度（单位/秒）：满高 0.9 约 2 秒落完
    private static final float SPIKE_LIFE_MIN = 0.55f;    // 光环最短寿命（矮刺也要有一点）
    private static final float SPIKE_LIFE_MAX = 2.10f;    // 光环最长寿命（高刺撑久一点）
    private static final float SPIKE_NEAR_RATIO = 0.55f;  // 「只在屏幕内」时落点收到的半径比例
    private static final float SPIKE_NEAR_POW = 1.70f;    // 落点往中心压的幂次，越大越挤中间
    private static final float TAP_SPIKE_H = 0.85f;       // 点一下冒出的那根有多高
    private static final int SPIKE_N = 100;     // 最多同时并存几根尖刺（上限，跟滑杆频率分开）
    private final float[] spikeX = new float[SPIKE_N];
    private final float[] spikeZ = new float[SPIKE_N];
    private final float[] spikeH = new float[SPIKE_N];
    private final float[] spikeUp = new float[SPIKE_N * 3];
    private final Random spikeRnd = new Random(20261216L);
    private float lastHi = 0f;                  // 高频段能量的慢跟随值，用来判"变音突增"
    private float hiBase = 0f;                  // 高频段的慢平均电平（约 0.7 秒），各音源自带基线
    private float spikeCd = 0f;                 // 两次冒尖刺之间的最小间隔
    private float spikeRate = 10f;              // 尖刺频率：每秒最多冒几根（2~100）
    private boolean spikeNear = false;          // 只在屏幕附近生成（落点往中间收，命中率更高）
    private boolean tapSpike = false;           // 点一下就在落点弹一根尖刺（跟涟漪互相独立）
    private int curLayout = 0, curGridView = -1;
    private float curAspect = 0f;
    private int uGridOn, uGridCell, uGridPlane, uGrid;

    private int uGradA, uGradB, uGradOn;
    private final float[] gradA = {1f, 0.76f, 0.30f};
    private final float[] gradB = {0.05f, 0.20f, 0.34f};
    private boolean gradOn = false;
    private int gAH = -1, gAS = -1, gBH = -1, gBS = -1;   // -1 = 还没算过

    // ---- 自定义背景照片 ----
    private int pBgPos, pTex, pUvScale, pUvOff, pDim;
    private int photoTex = 0;          // 0 = 没有照片，走内置深空底；>0 = 有效纹理
    private boolean bgClearPending;    // true = 用户把背景图清掉了，等 GL 线程删纹理
    private float photoAspect = 1f;
    private Bitmap pendingBg;          // 由解码线程放进来，GL 线程在下一帧上传

    private int fMVP, fPos, fTime, fFill;
    private int dMVP, dTime, dSeed;

    private int pillarVbo, floorVbo, dustVbo;
    private int pillarVertCount;
    private int pillarCount = -1;
    private float curTight = -1f;
    private int curRings = RINGS_DEF;
    private float curSize = 1f;
    /** 中央俯视专用的世界 z 拉伸系数，让椭圆盘贴合屏幕比例；其它机位恒为 1。 */
    private float zScale = 1f;

    private final float[] proj = new float[16];
    private final float[] view = new float[16];
    private final float[] vp = new float[16];

    private final float[] bands = new float[8];
    private final float[] shown = new float[8];
    private float lastT = -1f;
    private int lastBeat = 0;
    private float ringR = 9.0f;
    private static final int RING_N = 8;                 // 同时最多 8 道环（一根刺一道）
    private final float[] ringRad = new float[RING_N];   // 每道环当前半径
    private final float[] ringInt = new float[RING_N];   // 每道环当前亮度
    private final float[] ringPx = new float[RING_N];    // 圆心 x
    private final float[] ringPz = new float[RING_N];    // 圆心 z
    private final float[] ringAge = new float[RING_N];   // 已经存在多久（秒）
    private final float[] ringLife = new float[RING_N];  // 这道环总共活多久 = 它那根刺落地所需时间
    private final float[] ringBuf = new float[RING_N * 4];  // 上传用
    private boolean ringOneByOne = false;               // true = 全程（散完再起）；false = 经典（叠着发）
    private boolean pendRing = false;                   // 全程档挂起的下一次发射
    private float pendRingX = 0f, pendRingZ = 0f;
    private float pendRingLife = 1.0f;
    private int uRing4;
    private boolean pendingBeat = false;
    private static final float RING_OUT = 1.55f;      // 光环扫到这么远算散完
    private static final float RING_SPEED = 0.82f;    // 单位/秒，全程约 1.9 秒
    private float ringS = 0.0f;

    /** 建程序、建静态缓冲（地面/尘埃）、首次生成柱阵几何。只在 GL 线程调用一次。 */
    void init(Context context) {
        progPillar = buildProgram(VS_PILLAR, FS_PILLAR);
        progFloor = buildProgram(VS_FLOOR, FS_FLOOR);
        progDust = buildProgram(VS_DUST, FS_DUST);
        progBg = buildProgram(VS_BG, FS_BG);
        progPhoto = buildProgram(VS_BG, FS_PHOTO);
        aBgPos = GLES20.glGetAttribLocation(progBg, "aPos");
        bStyle = GLES20.glGetUniformLocation(progBg, "uStyle");
        bAspect = GLES20.glGetUniformLocation(progBg, "uAspect");
        float[] q = {-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f};
        IntBuffer ib = IntBuffer.allocate(1);
        GLES20.glGenBuffers(1, ib); bgVbo = ib.get(0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, bgVbo);
        FloatBuffer fb = FloatBuffer.allocate(q.length); fb.put(q).position(0);
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, q.length * 4, fb, GLES20.GL_STATIC_DRAW);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);

        aBase = GLES20.glGetAttribLocation(progPillar, "aBase");
        aMisc = GLES20.glGetAttribLocation(progPillar, "aMisc");
        aSize2 = GLES20.glGetAttribLocation(progPillar, "aSize2");

        uMVP = GLES20.glGetUniformLocation(progPillar, "uMVP");
        uChk = GLES20.glGetUniformLocation(progPillar, "uChk");
        uScan = GLES20.glGetUniformLocation(progPillar, "uScan");
        uFlash = GLES20.glGetUniformLocation(progPillar, "uFlash");
        uB = GLES20.glGetUniformLocation(progPillar, "uB");
        uSens = GLES20.glGetUniformLocation(progPillar, "uSens");
        uWidth = GLES20.glGetUniformLocation(progPillar, "uWidth");
        uFogN = GLES20.glGetUniformLocation(progPillar, "uFogN");
        uFillGrid = GLES20.glGetUniformLocation(progPillar, "uFillGrid");
        uFogF = GLES20.glGetUniformLocation(progPillar, "uFogF");
        uT = GLES20.glGetUniformLocation(progPillar, "uT");
        uSodium = GLES20.glGetUniformLocation(progPillar, "uSodium");
        uLight = GLES20.glGetUniformLocation(progPillar, "uLight");
        uRing = GLES20.glGetUniformLocation(progPillar, "uRing");
        uRing4 = GLES20.glGetUniformLocation(progPillar, "uRing4[0]");
        uStyle = GLES20.glGetUniformLocation(progPillar, "uStyle");
        uSpike = GLES20.glGetUniformLocation(progPillar, "uSpike[0]");
        uSpikeOn = GLES20.glGetUniformLocation(progPillar, "uSpikeOn");
        uSpikeOnly = GLES20.glGetUniformLocation(progPillar, "uSpikeOnly");
        uSpikeN = GLES20.glGetUniformLocation(progPillar, "uSpikeN");
        uStep = GLES20.glGetUniformLocation(progPillar, "uStep");
        uHNorm = GLES20.glGetUniformLocation(progPillar, "uHNorm");
        uFlip = GLES20.glGetUniformLocation(progPillar, "uFlip");
        uRot = GLES20.glGetUniformLocation(progPillar, "uRot");
        uRip = GLES20.glGetUniformLocation(progPillar, "uRip");
        uShrink = GLES20.glGetUniformLocation(progPillar, "uShrink");
        uBlast = GLES20.glGetUniformLocation(progPillar, "uBlast");
        uSlide = GLES20.glGetUniformLocation(progPillar, "uSlide");
        uEye = GLES20.glGetUniformLocation(progPillar, "uEye");
        uHueMat = GLES20.glGetUniformLocation(progPillar, "uHueMat");
        uSat = GLES20.glGetUniformLocation(progPillar, "uSat");
        uGradA = GLES20.glGetUniformLocation(progPillar, "uGradA");
        uGradB = GLES20.glGetUniformLocation(progPillar, "uGradB");
        uGradOn = GLES20.glGetUniformLocation(progPillar, "uGradOn");
        uGridOn = GLES20.glGetUniformLocation(progPillar, "uGridOn");
        uGridCell = GLES20.glGetUniformLocation(progPillar, "uGridCell");
        uGridPlane = GLES20.glGetUniformLocation(progPillar, "uGridPlane");
        uGrid = GLES20.glGetUniformLocation(progPillar, "uGrid");
        pBgPos = GLES20.glGetAttribLocation(progPhoto, "aPos");
        pTex = GLES20.glGetUniformLocation(progPhoto, "uTex");
        pUvScale = GLES20.glGetUniformLocation(progPhoto, "uUvScale");
        pUvOff = GLES20.glGetUniformLocation(progPhoto, "uUvOff");
        pDim = GLES20.glGetUniformLocation(progPhoto, "uDim");

        fMVP = GLES20.glGetUniformLocation(progFloor, "uMVP");
        fPos = GLES20.glGetAttribLocation(progFloor, "aPos");
        fTime = GLES20.glGetUniformLocation(progFloor, "uTime");
        fFill = GLES20.glGetUniformLocation(progFloor, "uFill");

        dMVP = GLES20.glGetUniformLocation(progDust, "uMVP");
        dTime = GLES20.glGetUniformLocation(progDust, "uTime");
        dSeed = GLES20.glGetAttribLocation(progDust, "aSeed");

        buildFloor();
        buildDust();
        buildPillars(800, 1.04f, RINGS_DEF, 1.0f);

        GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        GLES20.glDisable(GLES20.GL_CULL_FACE);
        GLES20.glClearColor(0.012f, 0.018f, 0.026f, 1.0f);
    }

    /**
     * 设置调色。hue=0、sat=100 时矩阵是单位阵、饱和度系数 1，
     * 着色器那两行等于恒等变换，与不调色逐像素一致。
     *
     * @param hue 色相 0..359
     * @param sat 饱和度百分数，100 = 原样
     */
    void setTint(int hue, int sat) {
        if (hue == tintHue && sat == tintSat) {
            return;
        }
        tintHue = hue;
        tintSat = sat;
        double a = Math.toRadians(hue);
        float c = (float) Math.cos(a);
        float s = (float) Math.sin(a);
        // 标准色相旋转矩阵（行主序写在注释里，下面按列主序填给 GLSL 的 mat3）
        //   [ .213+c*.787-s*.213   .715-c*.715-s*.715   .072-c*.072+s*.928 ]
        //   [ .213-c*.213+s*.143   .715+c*.285+s*.140   .072-c*.072-s*.283 ]
        //   [ .213-c*.213-s*.787   .715-c*.715+s*.715   .072+c*.928+s*.072 ]
        float m00 = 0.213f + c * 0.787f - s * 0.213f;
        float m01 = 0.715f - c * 0.715f - s * 0.715f;
        float m02 = 0.072f - c * 0.072f + s * 0.928f;
        float m10 = 0.213f - c * 0.213f + s * 0.143f;
        float m11 = 0.715f + c * 0.285f + s * 0.140f;
        float m12 = 0.072f - c * 0.072f - s * 0.283f;
        float m20 = 0.213f - c * 0.213f - s * 0.787f;
        float m21 = 0.715f - c * 0.715f + s * 0.715f;
        float m22 = 0.072f + c * 0.928f + s * 0.072f;
        // 列主序 = 上面的转置
        hueMat[0] = m00; hueMat[1] = m10; hueMat[2] = m20;
        hueMat[3] = m01; hueMat[4] = m11; hueMat[5] = m21;
        hueMat[6] = m02; hueMat[7] = m12; hueMat[8] = m22;
    }

    /**
     * 设置双色渐变染色：柱尖取 A、柱根取 B，中间平滑过渡。
     * 开启后色相/饱和度那套旋转自动让位（两条路互斥），关掉就回到原样。
     *
     * @param on 是否启用
     * @param ah A 色相 0..359   @param as A 饱和 50..160
     * @param bh B 色相 0..359   @param bs B 饱和 50..160
     */
    void setGradient(boolean on, int ah, int as, int bh, int bs) {
        if (on == gradOn && ah == gAH && as == gAS && bh == gBH && bs == gBS) {
            return;
        }
        gradOn = on;
        gAH = ah; gAS = as; gBH = bh; gBS = bs;
        hsvToRgb(ah, as, gradA);
        hsvToRgb(bh, bs, gradB);
    }

    /** 色相/饱和（带面板那套 50..160 的映射）→ RGB 0..1，写进 out。 */
    private static void hsvToRgb(int hue, int sat, float[] out) {
        float s2 = Math.min(1f, 0.25f + (sat - 50) / 160f);
        int c = android.graphics.Color.HSVToColor(new float[]{hue % 360f, s2, 0.95f});
        out[0] = android.graphics.Color.red(c) / 255f;
        out[1] = android.graphics.Color.green(c) / 255f;
        out[2] = android.graphics.Color.blue(c) / 255f;
    }

    /** 设置自定义背景图；传 null 表示恢复内置深空底。可从任意线程调用。 */
    void setBackgroundBitmap(Bitmap bmp) {
        synchronized (this) {
            if (pendingBg != null && pendingBg != bmp) {
                pendingBg.recycle();
            }
            pendingBg = bmp;
            if (bmp == null) {
                bgClearPending = true;   // 交给 GL 线程真正删除，别在 UI 线程碰 GL
            }
        }
    }

    /** GL 线程侧：把待处理的位图上传成纹理（必须在 GL 上下文里跑）。 */
    private void uploadPendingBg() {
        Bitmap bmp;
        synchronized (this) {
            bmp = pendingBg;
            pendingBg = null;
            // photoTex：0 = 没有背景图；>0 = 有效纹理
        }
        if (bmp == null) {
            // 用户清掉了自定义背景：这里必须真的删纹理，否则 2048² 的 RGBA 纹理会一直占着显存
            if (bgClearPending && photoTex > 0) {
                GLES20.glDeleteTextures(1, new int[]{photoTex}, 0);
                photoTex = 0;
            }
            bgClearPending = false;
            return;
        }
        bgClearPending = false;
        // 换图先删旧纹理，再建新的：不然每次换图都多留一张 2048² 的 RGBA 在显存里
        if (photoTex > 0) {
            GLES20.glDeleteTextures(1, new int[]{photoTex}, 0);
            photoTex = 0;
        }
        int[] t = new int[1];
        GLES20.glGenTextures(1, t, 0);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, t[0]);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLUtils.texImage2D(GLES20.GL_TEXTURE_2D, 0, bmp, 0);
        photoTex = t[0];
        photoAspect = bmp.getHeight() == 0 ? 1f : (float) bmp.getWidth() / (float) bmp.getHeight();
        bmp.recycle();   // 位图已经进显存，Java 侧立刻释放（2048² ≈ 16MB）
    }

    /**
     * 柱数 / 紧凑度 / 圈层 / 占屏变了才重建几何，避免每帧上传顶点。
     * 带 0.004 的容差：滑杆抖一下不会触发重建。重建是 CPU 算顶点再分段上传，1400 根柱约 30ms，
     * 拖动中频繁触发会卡，所以容差别调小。
     */
    void rebuildIfNeeded(int count, float tight, int rings, float size) {
        if (count != pillarCount || rings != curRings
                || Math.abs(tight - curTight) > 0.004f
                || Math.abs(size - curSize) > 0.004f
                || layoutDirty || layout != curLayout || gridView != curGridView) {
            layoutDirty = false;
            buildPillars(count, tight, rings, size);
        }
    }

    /**
     * 切换布局。圆盘是原来的同心环柱阵，网格是把方柱按方格铺满整屏（草图版，先不带光环）。
     *
     * @param lay 0 = 圆盘，1 = 网格
     * @param view 网格视角：0 斜俯 40° / 1 低斜 20° / 2 俯视 90° / 3 掠地 12° / 4 中高 62° / 5 对角 36° / 6 远眺 26°
     */
    void setLayout(int lay, int view) {
        int l = lay == 1 ? 1 : 0;
        // 这里必须与 Prefs.gridView 的上限一致：夹到 2 的话 3..6 全被吞成"俯视"
        int v = Math.max(0, Math.min(6, view));
        if (l == layout && v == gridView) {
            return;
        }
        layout = l;
        gridView = v;
        layoutDirty = true;
    }

    /**
     * 网格方阵唯一开放的可调项：形状（方块之间的缝隙）。
     * 柱数与占屏固定 —— 柱数 5000、按屏幕比例铺满，所以这里只收一个百分比。
     *
     * @param gapPct 留缝百分比，100 = 严丝合缝（会糊成一片），60 = 缝很宽
     */
    void setGrid(int count, int rows, int sizePct, int widthPct, int gapPct) {
        int c = Math.max(200, Math.min(5000, count));
        int r = Math.max(0, Math.min(120, rows));
        float sz = Math.max(0.6f, Math.min(1.6f, sizePct / 100f));
        float w = Math.max(0.30f, Math.min(1.00f, widthPct / 100f));
        float g = Math.max(0.60f, Math.min(1.00f, gapPct / 100f));
        if (c == gridCount && r == gridRows
                && Math.abs(sz - gridSize) < 0.004f
                && Math.abs(w - gridW) < 0.004f
                && Math.abs(g - gridGap) < 0.004f) {
            return;
        }
        gridCount = c;
        gridRows = r;
        gridSize = sz;
        gridW = w;
        gridGap = g;
        layoutDirty = true;
    }

    /**
     * 铺满全屏：柱子铺到屏幕四角之外，画面里看不到壁纸照片。
     * 圆盘是把整盘外扩、柱宽同比放大；网格是把缝隙收成 0、方阵再撑开一圈。
     */
    void setFill(boolean on) {
        if (on == fillOn) return;
        fillOn = on;
        layoutDirty = true;
    }

    /** 点一下屏幕就在落点弹一根尖刺（网格专属，跟点击涟漪各开各的）。 */
    void setTapSpike(boolean on) {
        tapSpike = on;
    }

    /** 尖刺落点是否集中到屏幕可见区（铺满后方阵铺得很远，随机撒会把刺撒到看不见的地方）。 */
    void setSpikeNear(boolean on) {
        spikeNear = on;
    }

    /** 尖刺频率（每秒几根），只影响尖刺档与纯尖刺档的发射间隔，不动几何。 */
    void setSpikeRate(float perSec) {
        spikeRate = Math.max(2f, Math.min(100f, perSec));
    }

    /** 网格分布：0 由内向外 / 1 由外向内 / 2 尖刺。切档要重建几何（band 写在顶点里）。 */
    void setGridDist(int d) {
        int v = Math.max(0, Math.min(3, d));
        if (v == gridDist) return;
        gridDist = v;
        layoutDirty = true;
    }

    /** 网格光环亮度，0~100，跟圆盘那套 ringPct 完全独立；不用重建几何，下一帧就生效。 */
    void setGridRing(int pct) {
        gridRingPct = Math.max(0f, Math.min(1f, pct / 100f));
    }

    /**
     * 尖刺的推进：高音突增时随机冒一根，旧的一律缓慢缩回。
     * <p>为什么用「高频段突增」判变音：8 个频段里 6/7 是人声和镲片的高频，唱到高音时这一段
     * 涨得最明显；用总的能量会被人声底噪带着乱冒。触发后 0.16 秒的冷却，防止一帧连发好几根。</p>
     */
    private void updateSpikes(float dt, float[] snap) {
        boolean on = layout == 1 && (gridDist == 2 || gridDist == 3);
        // 旧尖刺缓慢缩回：0.45/s，一根满高的尖刺约 2 秒落完
        for (int i = 0; i < SPIKE_N; i++) {
            if (spikeH[i] > 0f) {
                spikeH[i] = Math.max(0f, spikeH[i] - dt * SPIKE_FALL);
            }
        }
        float hi = snap[6] + snap[7] * 0.8f;               // 0 到约 1.8
        // 基线是 0.7 秒的慢平均。麦克风电平低、本地音乐电平高、整机混音居中，各自跟自己的基线比，
        // 所以判据是「此刻比平时亮了 35% 以上」，不靠写死的绝对阈值 —— 换音源一样能触发。
        hiBase += (hi - hiBase) * Math.min(1f, dt / 0.7f);
        float rise = hi - lastHi;
        lastHi += (hi - lastHi) * Math.min(1f, dt * 10f);
        if (spikeCd > 0f) spikeCd -= dt;
        if (!on) {
            hiBase = hi;
            lastHi = hi;
            return;
        }
        // 只要有声音就一直往外弹：不再等"重音突增"，冷却一过就补一根，
        // 声音越响冷却越短（0.10~0.20 秒），所以是连着弹而不是一下一下点。
        float floorH = Math.max(0.032f, hiBase * 0.55f);   // 底噪以下不动，避免安静时也在弹
        if (hi > floorH && spikeCd <= 0f) {
            float rel = hi / (hiBase + 0.06f);             // >1 表示比平时更亮
            float amp = Math.min(1.30f, rel);
            spawnSpike(Math.min(0.90f, 0.32f + amp * 0.26f + hi * 0.34f));
            // 发射间隔 = 1 / 每秒根数；声音越大再往短里压一点（最多压掉 35%）
            spikeCd = (1f / spikeRate) * (1f - 0.35f * Math.min(1f, hi));
        }
    }

    /** 挑当前最矮的槽（空槽优先），在方阵内随机落点，保证新旧尖刺不会互相顶掉高的。 */
    private void spawnSpike(float hgt) {
        if (spikeNear) {
            float ru = spikeRnd.nextFloat();
            float rv = spikeRnd.nextFloat();
            spawnSpikeAt(Math.copySign((float) Math.pow(Math.abs(ru * 2f - 1f), SPIKE_NEAR_POW), ru - 0.5f)
                            * gridHalfW * SPIKE_NEAR_RATIO,
                    Math.copySign((float) Math.pow(Math.abs(rv * 2f - 1f), SPIKE_NEAR_POW), rv - 0.5f)
                            * gridHalfH * SPIKE_NEAR_RATIO, hgt);
        } else {
            spawnSpikeAt((spikeRnd.nextFloat() * 2f - 1f) * gridHalfW * 0.78f,
                    (spikeRnd.nextFloat() * 2f - 1f) * gridHalfH * 0.78f, hgt);
        }
    }

    /** 在指定的世界坐标 (x,z) 发一根尖刺（点击落点也走这条路）。 */
    private void spawnSpikeAt(float x, float z, float hgt) {
        int free = -1;        // 已经彻底落完（高度 0）的槽
        int lowest = 0;       // 最矮的槽，兜底用
        for (int i = 0; i < SPIKE_N; i++) {
            if (spikeH[i] <= 0.0001f) {
                free = i;
                break;
            }
            if (spikeH[i] < spikeH[lowest]) {
                lowest = i;
            }
        }
        int slot;
        if (free >= 0) {
            slot = free;
        } else if (spikeH[lowest] <= 0.02f) {
            slot = lowest;    // 已经贴地了，等同一根收完再用
        } else {
            // 100 个槽全在半空：这一拍就不发。
            // 以前是直接盖掉最矮那根，所以刺会"落到一半突然凭空消失"，现在不会了。
            return;
        }
        spikeX[slot] = x;
        spikeZ[slot] = z;
        spikeH[slot] = hgt;
        // 这道环能活多久，跟着它那根刺走：刺以 0.45/秒往回落，所以寿命 = 高度 / 0.45。
        // 刺落地的那一刻，环也刚好淡到看不见 —— 不会再出现「刺没了环还在长」。
        float life = Math.max(SPIKE_LIFE_MIN, Math.min(SPIKE_LIFE_MAX, hgt / SPIKE_FALL));
        // 抬升一次 = 一次发射请求。经典档立刻叠着发（最多 8 道同时），
        // 全程档先记账，等场上一道都没有了再发下一道。
        if (ringOneByOne) {
            pendRing = true;
            pendRingX = spikeX[slot];
            pendRingZ = spikeZ[slot];
            pendRingLife = life;
        } else {
            int rs = 0;
            for (int i = 1; i < RING_N; i++) {
                if (ringInt[i] < ringInt[rs]) rs = i;
            }
            ringRad[rs] = 0.03f;
            ringInt[rs] = gridRingPct;
            ringPx[rs] = spikeX[slot];
            ringPz[rs] = spikeZ[slot];
            ringAge[rs] = 0f;
            ringLife[rs] = life;
        }
    }

    private void buildFloor() {
        // 铺满模式要把地面一直铺到地平线，所以这块面做得很大（关着的时候不画，不占开销）
        floorVbo = makeBuffer(new float[]{-40f, -40f, 40f, -40f, -40f, 40f, 40f, 40f});
    }

    private void buildDust() {
        float[] arr = new float[190 * 3];
        Random rnd = new Random(20241213L);
        for (int i = 0; i < 190; i++) {
            double a = rnd.nextDouble() * Math.PI * 2.0;
            double r = rnd.nextDouble() * 1.35 + 0.15;
            arr[i * 3] = (float) (Math.cos(a) * r);
            arr[i * 3 + 1] = (float) (Math.sin(a) * r);
            arr[i * 3 + 2] = rnd.nextFloat();
        }
        dustVbo = makeBuffer(arr);
    }

    /**
     * 同心环排布：环距固定，每环绕弧长均匀布点，间距自动解算到目标柱数，
     * 所以柱数只决定疏密、不改变圆盘尺寸。外圈=低频，内圈=高频（沿用已验收的旧版手感）。
     */
    /**
     * 同心环排布：环距固定（RINGS=17），每环绕弧长均匀布点，柱数只决定疏密、不改变圆盘尺寸。
     * 频段映射：半径归一化后 r → band = (r-r0)/(r1-r0)*7，所以<b>外圈低频、内圈高频</b>。
     * 椭圆系数 0.62 : 1.12 是透视下的视觉补偿，不是真实圆——俯视看仍是椭圆。
     */
    private void buildPillars(int count, float tight, int rings, float size) {
        // 5000 根时顶点缓冲约 7 MB（5000 × 36 顶点 × 40 B），是 1100 根的 4.5 倍，
        // 属一次性分配、不随帧变化；这里夹取与 Prefs.count 的上限必须一致。
        int c = Math.max(64, Math.min(5000, count));
        int R = Math.max(6, Math.min(40, rings));   // 圈层数夹取与 Prefs.rings 保持同步
        float sz = Math.max(0.6f, Math.min(1.6f, size));   // 与 Prefs.size 同一区间
        cellScale = 1f;   // 圆盘与普通网格：柱宽还是走 uGridCell / uWidth
        cellScaleZ = 1f;
        pillarCount = c;
        curTight = tight;
        curRings = R;
        curSize = sz;
        curLayout = layout;
        curGridView = gridView;

        // 网格布局走另一套几何：方阵铺满整屏，没有圆心也没有圈层
        if (layout == 1) {
            buildGrid(gridCount, gridSize, gridGap);
            return;
        }

        // 占屏比例在这里生效：r0/r1 等比缩放，柱子相对疏密不变，只是整个盘变大变小
        float t = Math.max(0.6f, Math.min(1.6f, tight)) * sz;
        // 铺满：整盘推到屏幕外面去，中心那个洞也填掉；柱宽在 draw() 里乘同一个 fillK
        fillK = fillOn ? 1.95f : 1f;
        float r0 = (fillOn ? 0.02f : 0.155f) * t;
        float r1 = 1.000f * t;   // 半径本身不变，外扩交给下面的坐标乘 fillK（否则会连乘两次）

        float[] rr = new float[R];
        for (int i = 0; i < R; i++) {
            // R==1 时 R-1 会除零，这里兜底成单圈落在中心
            rr[i] = R == 1 ? r0 : r0 + (r1 - r0) * (i / (float) (R - 1));
        }

        // 解弧长间距 s：点多就放大间距，几轮即收敛
        float s = 0.062f;
        int[] rn = new int[R];
        for (int pass = 0; pass < 5; pass++) {
            int sum = 0;
            for (int i = 0; i < R; i++) {
                rn[i] = Math.max(6, Math.round((float) (Math.PI * 2.0 * rr[i] / s)));
                sum += rn[i];
            }
            if (Math.abs(sum - c) <= Math.max(6, c / 150)) {
                break;
            }
            s *= sum / (float) c;
        }

        int total = 0;
        for (int i = 0; i < R; i++) {
            total += rn[i];
        }

        geomBegin(total * 36);

        Random rnd = new Random(20240101L);
        for (int i = 0; i < R; i++) {
            float r = rr[i];
            int n = rn[i];
            float band = (r - r0) / Math.max(1.0e-4f, (r1 - r0)) * 7.0f;
            float phase = i * 0.37f;
            for (int j = 0; j < n; j++) {
                double ang = j * (Math.PI * 2.0) / n + phase;
                float x = (float) (Math.cos(ang) * r * 0.62) * fillK;
                float z = (float) (Math.sin(ang) * r * 1.12) * fillK;
                float var = 0.3f + rnd.nextFloat() * 0.7f;
                cellPar = 0f;                       // 圆盘不做棋盘翻面，奇偶恒 0
                addBox(x, z, band, var);
            }
        }
        geomEnd();
    }

    // ------------------------------------------------------------------ 几何上传
    /**
     * 开始一批几何：VBO 只分配（或复用）一次，大小按本次顶点数，之后靠 {@link #flushChunk()} 分段填。
     * 这样显存里始终只有一份顶点，CPU 侧的中转缓冲也和几何大小无关。
     */
    private void geomBegin(int totalVerts) {
        if (chunk == null) {
            chunk = ByteBuffer.allocateDirect(CHUNK_VERTS * STRIDE * 4)
                    .order(ByteOrder.nativeOrder()).asFloatBuffer();
        }
        chunk.clear();
        chunkFill = 0;
        vboFloats = 0;
        if (pillarVbo == 0) {
            int[] ids = new int[1];
            GLES20.glGenBuffers(1, ids, 0);
            pillarVbo = ids[0];
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, pillarVbo);
        // data = null：只分配显存不传数据，后面按段 glBufferSubData 填进去
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, totalVerts * STRIDE * 4, null,
                GLES20.GL_DYNAMIC_DRAW);
        pillarVertCount = totalVerts;
    }

    /** 把中转缓冲里攒着的顶点刷进 VBO，然后清空继续写。 */
    private void flushChunk() {
        if (chunkFill <= 0) {
            return;
        }
        chunk.position(0);
        chunk.limit(chunkFill);
        GLES20.glBufferSubData(GLES20.GL_ARRAY_BUFFER, vboFloats * 4, chunkFill * 4, chunk);
        vboFloats += chunkFill;
        chunk.clear();
        chunkFill = 0;
    }

    /** 收尾：刷掉剩下的、解绑。 */
    private void geomEnd() {
        flushChunk();
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
    }

    /** 一根柱：一个立方体，corner 用 -0.5..0.5，宽度由 uWidth 缩放。 */
    /** 往缓冲里塞一根长方体：6 面 × 2 三角 × 3 顶点 = 36 个顶点，统一走 {@link #v}。 */
    /**
     * 网格布局：把 c 根方柱按 cols×rows 铺满一个和屏幕同比例的矩形，
     * 每根柱子的边长就等于格子边长，所以铺满后**没有缝**（这是用户要的"直接铺满"）。
     *
     * 频段按到中心的归一化距离分 8 段：中心是低频、四角是高频，
     * 这样整屏就是一面向外扩散的方块频谱墙，而不是圆盘那一圈圈同心环。
     */
    private void buildGrid(int count, float sz, float gap) {
        float aspect = curAspect <= 0.02f ? 1f : curAspect;
        // 半高 1.80：相机是按 1.30 的参考框算的，网格故意做大 38%，
        // 这样倾斜看时四条边都甩到屏幕外，画面里看不到"网格的边界弧"。
        float halfH = 1.80f * sz;
        float halfW = halfH * Math.max(0.35f, aspect);

        // 让格子尽量接近正方形：先按面积比定列数，再按屏幕比例反推行数
        int cols;
        int rows;
        if (gridRows > 0) {
            // 手动行数：先定纵深几行，再按总格数反推列数，格子因此会变成扁长方形
            rows = Math.max(2, Math.min(120, gridRows));
            cols = Math.max(2, Math.round((float) count / rows));
        } else {
            cols = Math.max(2, Math.round((float) Math.sqrt(count * aspect)));
            rows = Math.max(2, Math.round(cols / aspect));
        }

        // 用户当前设定下的格子边长：铺满时"眼皮底下"那一片就按这个密度铺，手感跟没开铺满一样
        float cellW0 = 2f * halfW / cols;
        float cellH0 = 2f * halfH / rows;

        boolean warp = fillOn;
        if (warp) {
            halfH = FILL_FAR;
            halfW = FILL_FAR * Math.max(0.35f, aspect);
            // 中心斜率 = FILL_NEAR，所以近处格子大小等于手调时的；越往外立方放大，
            // 透视一压缩，远处格子看着还是差不多大，于是能一路铺到视野尽头而数量不炸。
            cols = Math.max(2, Math.round(2f * halfW * FILL_NEAR / Math.max(1e-4f, cellW0)));
            rows = Math.max(2, Math.round(2f * halfH * FILL_NEAR / Math.max(1e-4f, cellH0)));
            long tot = (long) cols * (long) rows;
            if (tot > FILL_CELLS) {
                float k = (float) Math.sqrt(FILL_CELLS / (double) tot);
                cols = Math.max(2, Math.round(cols * k));
                rows = Math.max(2, Math.round(rows * k));
            }
        }
        gridHalfW = halfW;
        gridHalfH = halfH;
        float cw = 2f * halfW / cols;
        float ch = 2f * halfH / rows;
        // 铺满 = 严丝合缝：缝隙与柱粗都拉满，柱顶连成一整片（留 2% 重叠防共面闪烁）
        // 铺满：形状固定严丝合缝（缝隙归 0），柱粗交给你那条滑杆调 ——
        // 铺满档单独放大 2.4 倍：100% 时相邻柱体大幅重叠、柱顶连成一整块厚墙，
        // 拉到 40% 左右才回到"严丝合缝"，再往下才是分开的细柱。
        float gEff = warp ? 1.00f : gap;
        float wEff = warp ? gridW * 2.4f : gridW;
        // 铺满时柱宽由顶点里的 aSize2 逐格决定，这里只传缝隙×柱粗的倍率
        gridCellW = warp ? gEff * wEff : cw * gEff * wEff;
        gridCellH = warp ? gEff * wEff : ch * gEff * wEff;

        int total = cols * rows;
        geomBegin(total * 36);

        Random rnd = new Random(20240101L);
        float inv = 1f / (float) Math.sqrt(2.0);   // 角落到中心的距离归一化（对角 45°）
        for (int j = 0; j < rows; j++) {
            float tv = -1f + 2f * (j + 0.5f) / rows;
            float z = warp ? warpGrid(tv) * halfH : -halfH + ch * (j + 0.5f);
            float chL = warp
                    ? 0.5f * (warpGrid(Math.min(1f, tv + 1f / rows))
                    - warpGrid(Math.max(-1f, tv - 1f / rows))) * halfH
                    : ch;
            for (int i = 0; i < cols; i++) {
                float tu = -1f + 2f * (i + 0.5f) / cols;
                float x = warp ? warpGrid(tu) * halfW : -halfW + cw * (i + 0.5f);
                float cwL = warp
                        ? 0.5f * (warpGrid(Math.min(1f, tu + 1f / cols))
                        - warpGrid(Math.max(-1f, tu - 1f / cols))) * halfW
                        : cw;
                cellScale = warp ? cwL : 1f;    // x 向边长
                cellScaleZ = warp ? chL : 1f;   // z 向边长
                float nx = x / Math.max(1e-4f, halfW);
                float nz = z / Math.max(1e-4f, halfH);
                float rr = (float) Math.min(1.0, Math.sqrt(nx * nx + nz * nz) * inv);
                // 0：中心低频、四角高频（旧行为）；1：反过来；2：尖刺不用 band，随便填
                float band = gridDist == 1 ? (1.0f - rr) * 7.0f : rr * 7.0f;
                float var = 0.3f + rnd.nextFloat() * 0.7f;
                cellPar = ((i + j) & 1) == 0 ? 0f : 1f;   // 棋盘翻面用的格子奇偶
                addBox(x, z, band, var);
            }
        }
        cellScale = 1f;
        geomEnd();
    }

    /** 铺满时网格坐标的扭曲：中心段接近线性（保住手调时的密度），边缘立方放大（把方阵推到视野尽头） */
    private static float warpGrid(float t) {
        float a = Math.abs(t);
        float r = FILL_NEAR * a + (1f - FILL_NEAR) * a * a * a;
        return t < 0f ? -r : r;
    }

    private void addBox(float cx, float cz, float band, float var) {
        float x0 = cx - 0.5f, x1 = cx + 0.5f;
        float z0 = cz - 0.5f, z1 = cz + 0.5f;

        // +X
        v(cx, cz, x1, z0, 0f, 1f, 0f, 0f, band, var);
        v(cx, cz, x1, z0, 1f, 1f, 0f, 0f, band, var);
        v(cx, cz, x1, z1, 1f, 1f, 0f, 0f, band, var);
        v(cx, cz, x1, z0, 0f, 1f, 0f, 0f, band, var);
        v(cx, cz, x1, z1, 1f, 1f, 0f, 0f, band, var);
        v(cx, cz, x1, z1, 0f, 1f, 0f, 0f, band, var);
        // -X
        v(cx, cz, x0, z1, 0f, -1f, 0f, 0f, band, var);
        v(cx, cz, x0, z1, 1f, -1f, 0f, 0f, band, var);
        v(cx, cz, x0, z0, 1f, -1f, 0f, 0f, band, var);
        v(cx, cz, x0, z1, 0f, -1f, 0f, 0f, band, var);
        v(cx, cz, x0, z0, 1f, -1f, 0f, 0f, band, var);
        v(cx, cz, x0, z0, 0f, -1f, 0f, 0f, band, var);
        // +Z
        v(cx, cz, x1, z1, 0f, 0f, 0f, 1f, band, var);
        v(cx, cz, x1, z1, 1f, 0f, 0f, 1f, band, var);
        v(cx, cz, x0, z1, 1f, 0f, 0f, 1f, band, var);
        v(cx, cz, x1, z1, 0f, 0f, 0f, 1f, band, var);
        v(cx, cz, x0, z1, 1f, 0f, 0f, 1f, band, var);
        v(cx, cz, x0, z1, 0f, 0f, 0f, 1f, band, var);
        // -Z
        v(cx, cz, x0, z0, 0f, 0f, 0f, -1f, band, var);
        v(cx, cz, x0, z0, 1f, 0f, 0f, -1f, band, var);
        v(cx, cz, x1, z0, 1f, 0f, 0f, -1f, band, var);
        v(cx, cz, x0, z0, 0f, 0f, 0f, -1f, band, var);
        v(cx, cz, x1, z0, 1f, 0f, 0f, -1f, band, var);
        v(cx, cz, x1, z0, 0f, 0f, 0f, -1f, band, var);
        // +Y
        v(cx, cz, x0, z0, 1f, 0f, 1f, 0f, band, var);
        v(cx, cz, x0, z1, 1f, 0f, 1f, 0f, band, var);
        v(cx, cz, x1, z1, 1f, 0f, 1f, 0f, band, var);
        v(cx, cz, x0, z0, 1f, 0f, 1f, 0f, band, var);
        v(cx, cz, x1, z1, 1f, 0f, 1f, 0f, band, var);
        v(cx, cz, x1, z0, 1f, 0f, 1f, 0f, band, var);
        // -Y
        v(cx, cz, x0, z1, 0f, 0f, -1f, 0f, band, var);
        v(cx, cz, x0, z0, 0f, 0f, -1f, 0f, band, var);
        v(cx, cz, x1, z0, 0f, 0f, -1f, 0f, band, var);
        v(cx, cz, x0, z1, 0f, 0f, -1f, 0f, band, var);
        v(cx, cz, x1, z0, 0f, 0f, -1f, 0f, band, var);
        v(cx, cz, x1, z1, 0f, 0f, -1f, 0f, band, var);
    }

    /**
     * 塞一个顶点：把 9 个字段压成 STRIDE(7) 个 float 写进缓冲。
     *
     * @param cx,cz 柱心平面坐标      @param x,z 顶点平面坐标（相对柱心只差 ±0.5）
     * @param y     0 = 柱底、1 = 柱顶
     * @param nx,ny,nz 面法线（只可能是六个轴向之一）
     */
    private void v(float cx, float cz, float x, float z, float y,
                   float nx, float ny, float nz, float band, float var) {
        // corner.x / corner.y 本来只有 0 和 1，直接当两个 bit 用
        int kx = (x - cx) > 0f ? 1 : 0;
        int ky = (z - cz) > 0f ? 1 : 0;
        // 法线 → 0..5 的面编号，顺序要和着色器里那张表一一对应
        int face;
        if (nx > 0.5f) face = 0;
        else if (nx < -0.5f) face = 1;
        else if (nz > 0.5f) face = 2;
        else if (nz < -0.5f) face = 3;
        else if (ny > 0.5f) face = 4;
        else face = 5;
        float packed = kx + 2f * ky + 4f * (y > 0.5f ? 1f : 0f) + 8f * face + 48f * cellPar;
        chunk.put(cx).put(cz).put(packed).put(band).put(var)
                .put(cellScale).put(cellScaleZ);
        chunkFill += STRIDE;
        if (chunkFill >= chunk.capacity()) {
            flushChunk();
        }
    }

    /** 当前写入的格子两个方向的实际边长：1 = 普通网格（柱宽走 uGridCell），铺满时远处格子 >1 */
    private float cellScale = 1f;
    private float cellScaleZ = 1f;
    /** 棋盘奇偶：0 / 1，网格里按 (i+j) 取，圆盘布局恒为 0 */
    private float cellPar = 0f;

    /**
     * 长按蓄力：按住期间柱阵被"吸"向中心并压低，松手由 {@link #releaseBlast()} 结算爆发。
     * 只写目标值，真正的缓动在 draw() 里按时间算，所以调用线程随便（UI 线程即可）。
     */
    /** 桌面滑动进度（-0.5 最左 .. +0.5 最右）。只存目标值，缓动在 draw 里做。 */
    void setParallax(float p) {
        parallaxTarget = p < -0.5f ? -0.5f : (p > 0.5f ? 0.5f : p);
    }

    /** 预览态开关：系统壁纸选择器里没有音频，用合成波形让柱阵自己动，避免一排死柱。 */
    void setDemo(boolean v) {
        demo = v;
    }

    void chargeTo(float v) {
        chargeTarget = v < 0f ? 0f : (v > 1f ? 1f : v);
    }

    /** 松手：给一次向外冲量，同时撤销蓄力。冲量在 draw 里按指数衰减回 0。 */
    void releaseBlast() {
        chargeTarget = 0f;
        blastKick = true;
    }

    /** 在屏幕上点一下（nx, ny 是 0..1 的屏幕坐标，左上角原点），从落点起一圈涟漪。 */
    /**
     * 点击涟漪：把触摸点 (nx,ny ∈ 0..1) 反投影到世界 y=0 平面，得到圆心。
     * 因为柱阵整体在转（uRot），必须再按 -rotAngle 把圆心转回「未旋转坐标系」，
     * 否则涟漪圆心会跟柱阵错位。z = 半径（负值表示无涟漪），w = 强度。
     */
    void ripple(float nx, float ny, int w, int h) {
        ripple(nx, ny, w, h, true);
    }

    /**
     * @param drawRing false = 只借这次点击算世界落点（弹尖刺用），不要在屏幕上画涟漪
     */
    void ripple(float nx, float ny, int w, int h, boolean drawRing) {
        if (vp[0] == 0f) {
            return;
        }
        try {
            float[] inv = ripInv;
            if (!Matrix.invertM(inv, 0, vp, 0)) {
                return;
            }
            float x = nx * 2f - 1f, y = 1f - ny * 2f;
            float[] a = unproject(inv, x, y, -1f, ripNear);
            float[] b = unproject(inv, x, y, 1f, ripFar);
            if (a == null || b == null) {
                return;
            }
            float dy = b[1] - a[1];
            if (Math.abs(dy) < 1e-5f) {
                return;
            }
            float t = (0f - a[1]) / dy;                     // 打到 y = 0 平面
            float px = a[0] + (b[0] - a[0]) * t;
            float pz = a[2] + (b[2] - a[2]) * t;
            if (px > 2.2f) px = 2.2f;
            if (px < -2.2f) px = -2.2f;
            if (pz > 2.2f) pz = 2.2f;
            if (pz < -2.2f) pz = -2.2f;
            // 场景在转，这里把落点按 -rotAngle 转回未旋转坐标系
            float c = (float) Math.cos(-rotAngle), sn = (float) Math.sin(-rotAngle);
            rip[0] = px * c - pz * sn;
            rip[1] = px * sn + pz * c;
            rip[2] = 0f;
            rip[3] = drawRing ? 1f : 0f;   // 强度 0 = 不画这圈涟漪，只用来定位
            // 网格专属：点一下顺手在同一个落点弹一根尖刺（尖刺档 / 纯尖刺档才看得见）
            if (tapSpike && layout == 1) {
                spawnSpikeAt(rip[0], rip[1], TAP_SPIKE_H);
            }
        } catch (Throwable ignored) {
        }
    }

    /** 反投影一个屏幕点，结果写进 out（复用缓冲），返回 out 或 null。 */
    private float[] unproject(float[] inv, float x, float y, float z, float[] out) {
        float w0 = inv[0] * x + inv[4] * y + inv[8] * z + inv[12];
        float w1 = inv[1] * x + inv[5] * y + inv[9] * z + inv[13];
        float w2 = inv[2] * x + inv[6] * y + inv[10] * z + inv[14];
        float w3 = inv[3] * x + inv[7] * y + inv[11] * z + inv[15];
        if (Math.abs(w3) < 1e-6f) {
            return null;
        }
        out[0] = w0 / w3;
        out[1] = w1 / w3;
        out[2] = w2 / w3;
        return out;
    }

    /** 手机被晃了一下：给镜头一个横向冲量，会回弹。 */
    /** 手机被晃：ax/az 是手机坐标系里的加速度方向，整片柱阵顺着这个方向被推走，再被拉回。 */
    /**
     * 摇晃联动：把加速度计的横向分量换成平面冲量（不是镜头抖动）。
     * 冲量 = min(2.2, 1.0 + (|a|-1.8)*0.45)，摇得越猛推得越远但有上限；
     * 位移由 draw() 里的弹簧（k=13、阻尼 2.6）拉回，会过冲一点再停。
     */
    void shake(float ax, float az) {
        float len = (float) Math.hypot(ax, az);
        if (len < 0.6f) {                        // 方向太弱就随便挑个方向，别推成 0
            ax = 1f;
            az = 0f;
            len = 1f;
        }
        float imp = Math.min(2.2f, 1.0f + (len - 1.8f) * 0.45f);   // 摇得越猛推得越远，但有上限
        if (imp < 0.7f) {
            imp = 0.9f;
        }
        slideVX += ax / len * imp;
        slideVZ += az / len * imp;
    }

    void shake() {
        shake(1f, 0f);
    }

    private final float[] snapBuf = new float[8];

    // 涟漪反投影的复用缓冲：点一下全新分配 6 个数组没必要，触摸在低端机上也算热路径
    private final float[] ripInv = new float[16];
    private final float[] ripNear = new float[3];
    private final float[] ripFar = new float[3];
    private final float[] snapNowBuf = new float[8];

    /**
     * 画一帧。所有参数由调用方（壁纸线程）从缓存的 {@link Params} 传入，
     * 这里不再碰 SharedPreferences，保证每帧零 IO、零分配。
     *
     * @param time     自启动以来的秒数，用于呼吸、旋转、涟漪推进
     * @param sens     灵敏度倍率，作用在 uSens 上（clamp 到 1 前）
     * @param ringPct  光环亮度 0..1
     * @param rise     0=由内向外扩散 1=由外向内
     * @param cam      0..5 预设机位（5=中央视角），6=自由（用 freeCam）
     * @param freeCam  {距离 d, 仰角 θ°, 目标高度 ty}，自由视角才用
     * <p>一帧里的顺序固定：读参数 → 推时间/能量 → 更新尖刺与光环 → 传 uniform → 画背景/照片/立柱/地面/尘埃。
     * 性能上的几条硬约定：参数走 volatile 快照不查 SharedPreferences；uniform 只在需要时上传
     * （尖刺按实际在飞的根数紧凑上传）；几何只在布局参数变化超过容差时重建；顶点已打包成 7 个 float。</p>
     *
     * @param fun      位掩码：1=涟漪 2=摇晃 4=低频点头 8=蓄力爆裂 16=安静收拢
     *                 32=棋盘翻面 64=雷达扫描 128=踩点闪顶（后三位只给网格）
     */
    void draw(int w, int h, float time, float sens, float ringPct, int count,
              float width, float tight, int style, int rise, boolean ringFull, int cam, float[] freeCam,
              boolean spin, int fun, int rings, float size) {
        if (tintSat < 0) {
            setTint(0, 100);          // 兜底：没设过调色时矩阵必须是单位阵，否则柱子全黑
        }
        uploadPendingBg();
        // 网格布局按屏幕比例铺格，宽高比一变（转屏、折叠屏）就得重算
        if (layout == 1) {
            float aspectNow = h == 0 ? 1f : (float) w / (float) h;
            if (Math.abs(aspectNow - curAspect) > 0.01f) {
                curAspect = aspectNow;
                layoutDirty = true;
            }
        }
        rebuildIfNeeded(count, tight, rings, size);

        GLES20.glViewport(0, 0, w, h);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT | GLES20.GL_DEPTH_BUFFER_BIT);

        float dt = lastT < 0f ? 0.016f : Math.min(0.1f, time - lastT);
        lastT = time;

        // 趣味合集：低频点头 + 摇晃回弹
        AudioHub.snapshotInto(snapNowBuf);
        if (demo) {
            // 预览态没有音频：喂一段合成波形，尖刺在壁纸选择器里也能演示出来
            for (int i = 0; i < 8; i++) {
                float dv = 0.52f
                        + 0.26f * (float) Math.sin(time * 1.6f + i * 0.78f)
                        + 0.14f * (float) Math.sin(time * 3.3f + i * 1.9f);
                snapNowBuf[i] = dv < 0f ? 0f : dv;
            }
        }
        float[] snapNow = snapNowBuf;
        float bobTarget = (fun & 4) != 0 ? -0.085f * Math.min(1f, snapNow[0] * 1.5f) : 0f;
        bob += (bobTarget - bob) * Math.min(1f, 16f * dt);
        // 摇晃：整片柱阵被推走，弹簧 k=13、阻尼 2.6 把它拽回来，会过冲一点再停
        if (Math.abs(slideX) > 1e-5f || Math.abs(slideZ) > 1e-5f
                || Math.abs(slideVX) > 1e-5f || Math.abs(slideVZ) > 1e-5f) {
            slideVX += (-slideX * 13f - slideVX * 2.6f) * dt;
            slideVZ += (-slideZ * 13f - slideVZ * 2.6f) * dt;
            slideX += slideVX * dt;
            slideZ += slideVZ * dt;
            // 位移限幅，再猛也只在柱阵自己能承受的范围内滑
            if (slideX > 0.55f) slideX = 0.55f;
            if (slideX < -0.55f) slideX = -0.55f;
            if (slideZ > 0.55f) slideZ = 0.55f;
            if (slideZ < -0.55f) slideZ = -0.55f;
            if (Math.abs(slideX) < 1e-4f && Math.abs(slideVX) < 1e-4f) {
                slideX = 0f;
                slideVX = 0f;
            }
            if (Math.abs(slideZ) < 1e-4f && Math.abs(slideVZ) < 1e-4f) {
                slideZ = 0f;
                slideVZ = 0f;
            }
        }
        float slideOn = (fun & 2) != 0 ? 1f : 0f;
        float eyeX = 0f;
        float roll = 0f;
        float bobY = (fun & 4) != 0 ? bob : 0f;

        Matrix.perspectiveM(proj, 0, 40f, h == 0 ? 1f : (float) w / (float) h, 0.1f, 20f);
        // 所有机位统一按「距离 d + 仰角 theta + 目标高度 ty」算，预设和自由视角走同一套公式
        float d, th, ty;
        if (cam == 0) { d = 4.37f; th = 31.8f; ty = 0.14f; }        // 平视
        else if (cam == 1) { d = 3.63f; th = 5.2f; ty = 0.62f; }    // 低角
        else if (cam == 2) { d = 5.19f; th = 74.4f; ty = 0.00f; }   // 俯视中央
        else if (cam == 3) { d = 4.53f; th = 45.0f; ty = 0.00f; }   // 斜俯 45°
        else if (cam == 4) { d = 2.80f; th = -9.0f; ty = 0.45f; }   // 贴地仰望，柱林变成一堵墙
        // 中央视角：镜头在圆盘正上方垂直往下看（θ=90°），同心圈摊成完美同心圆。
        // 想让环「铺满整屏」，光拉近相机不够：环在世界里是椭圆（x 半径 0.62t、z 半径 1.12t），
        // 宽高比 0.55，而手机屏幕约 0.45，两者不匹配时总有一边留白。
        // 所以这里除了算距离，还把世界 z 方向按屏幕比例拉伸，让投影后的椭圆刚好贴合屏幕，
        // 再取横竖两个约束里更严的那个距离，四周留 4% 边距。
        else if (cam == 5) {
            float t2 = Math.max(0.6f, Math.min(1.6f, tight)) * Math.max(0.6f, Math.min(1.6f, size));
            float xR = t2 * 0.62f;
            float zR = t2 * 1.12f;
            float tanHalf = (float) Math.tan(Math.toRadians(20.0));   // 透视是 40° 垂直视场
            float aspect = (h == 0) ? 1f : (float) w / (float) h;
            // 把椭圆盘的宽高比拉到与屏幕一致；夹在 0.6..1.6，极端比例不至于把柱子拉成条
            zScale = Math.max(0.6f, Math.min(1.6f, (xR / Math.max(0.2f, aspect)) / zR));
            float dFitH = xR / (tanHalf * aspect);
            float dFitV = zR * zScale / tanHalf;
            d = Math.max(dFitH, dFitV) * 1.04f;
            th = 90.0f;
            ty = 0.00f;
        }
        else { d = freeCam[0]; th = freeCam[1]; ty = freeCam[2]; }  // 自由（6）

        // 网格布局不走预设机位：它的"地盘"是按屏幕比例算出来的矩形，
        // 必须按这个矩形反推相机距离，否则不是裁掉就是四周一圈黑边。
        float yaw = 0f;        // 只有「对角」那档要沿对角线看，其余机位一律 0（保持旧画面逐像素不变）
        if (layout == 1) {
            // 相机永远按「参考框 1.30」算距离，网格实际做到 1.80，多出来的部分自动甩出屏幕
            float tanHalf = (float) Math.tan(Math.toRadians(20.0));
            float fitD = 1.30f / tanHalf;
            switch (gridView) {
                case 1: d = fitD * 0.46f; th = 20f; break;        // 低斜 20°：站在方块林子里，起伏最凶
                case 2: d = fitD * 1.03f; th = 90f; break;        // 正上方俯视：纯马赛克，靠明暗看高低
                case 3: d = fitD * 0.72f; th = 12f; break;        // 掠地 12°：贴地看柱林剪影，低频一来像地面在呼吸
                case 4: d = fitD * 0.85f; th = 62f; break;        // 中高 62°：顶面为主，每格多高一眼看清
                case 5: d = fitD * 0.72f; th = 36f; yaw = 45f; break;  // 对角 45°：方阵转成菱形，纵深最强
                case 6: d = fitD * 0.95f; th = 26f; break;        // 远眺 26°：拉远，整片缩成一座小城
                default: d = fitD * 0.66f; th = 40f;              // 斜俯 40°：全景，每块方块又有纵深
            }
            ty = 0f;
        }
        if (cam != 5 || layout == 1) {
            zScale = 1f;      // 只有中央俯视需要拉伸，其它机位保持原样
        }
        double t = Math.toRadians(th);
        double yw = Math.toRadians(yaw);
        float eyeY = ty + (float) (d * Math.sin(t));
        float eyeZ = (float) (d * Math.cos(t) * Math.cos(yw));   // yaw=0 时与原式完全相同
        // 视差：镜头跟着桌面滑动横移，注视点只跟一半，近处动得多、远处动得少
        parallax += (parallaxTarget - parallax) * (1f - (float) Math.exp(-dt / 0.10f));
        float px = layout == 1 ? 0f : parallax * d * 0.26f;   // 网格铺满时横移会露出边
        // up 向量用 (0, cosθ, -sinθ) 而不是写死 (0,1,0)：
        //   θ=0 时正好退化成 (0,1,0)，与旧写法矩阵逐元素相同，其它机位不受影响；
        //   θ=90°（正上方俯视）时写死 (0,1,0) 会与视线平行，叉乘为零得到 NaN 矩阵直接黑屏。
        // 对角档：机位绕 Y 轴偏 45°，盯的还是方阵中心；其余档 yaw=0，up 与原写法逐元素相同
        eyeX = px + (float) (d * Math.cos(t) * Math.sin(yw));
        float tx = px * 0.45f;
        float st = (float) Math.sin(t);
        float ux = 0f, uy = (float) Math.cos(t), uz = -st;
        if (yaw != 0f) {
            float hl = (float) Math.hypot(eyeX - tx, eyeZ);
            if (hl > 1e-4f) { ux = -st * (eyeX - tx) / hl; uz = -st * eyeZ / hl; }
        }
        Matrix.setLookAtM(view, 0, eyeX, eyeY + bobY, eyeZ, tx, ty + bobY, 0f, ux, uy, uz);
        final float camEyeY = eyeY + bobY, camEyeZ = eyeZ;
        if (zScale != 1f) {
            // view * S：在世界坐标里沿 z 拉伸，柱子的高度（y）不受影响
            Matrix.scaleM(view, 0, 1f, 1f, zScale);
        }
        Matrix.multiplyMM(vp, 0, proj, 0, view, 0);

        AudioHub.snapshotInto(snapBuf);
        float[] snap = snapBuf;
        boolean stale = AudioHub.isStale() || AudioHub.isQuiet();
        if (demo) {
            // 预览态：没接音频，用两路正弦叠一个像鼓点的波形，让选择器里也是"活的"
            for (int i = 0; i < 8; i++) {
                float dv = 0.52f
                        + 0.26f * (float) Math.sin(time * 1.6f + i * 0.78f)
                        + 0.14f * (float) Math.sin(time * 3.3f + i * 1.9f);
                snap[i] = dv < 0f ? 0f : dv;
            }
            stale = false;
        }
        for (int i = 0; i < 8; i++) {
            float v = snap[i];
            if (stale) {
                v = (float) Math.sin(0.9f * time + i * 0.55f) * 0.006f + 0.010f;
            }
            // 按时间缓动：起 0.07s、落 0.42s。与帧率无关，15fps 省电模式也是同一条曲线
            float tau = v > shown[i] ? 0.07f : 0.42f;
            float k = 1.0f - (float) Math.exp(-dt / tau);
            shown[i] += (v - shown[i]) * k;
            bands[i] = shown[i];
        }

        // 旋转：能量平均值驱动角速度，静音时慢慢回到正面
        float en = 0f;
        for (int i = 0; i < 8; i++) en += bands[i];
        en /= 8f;
        if (rip[2] >= 0f) {                       // 涟漪向前推进，超出柱阵就结束
            rip[2] += 2.5f * dt;
            if (rip[2] > 3.4f) {
                rip[2] = -1f;
                rip[3] = 0f;
            }
        }
        float ripAmp = (fun & 1) != 0 && rip[2] >= 0f ? (float) Math.exp(-rip[2] * 0.55) : 0f;

        // —— 蓄力：按住时 0.18s 内吸到位，松手 0.3s 内弹回 ——
        boolean blastOn = (fun & 8) != 0;
        float ct = blastOn ? chargeTarget : 0f;
        float tauC = ct > charge ? 0.18f : 0.30f;
        charge += (ct - charge) * (1f - (float) Math.exp(-dt / tauC));

        // —— 爆裂冲量：起手 1.0，指数衰减，约 0.55 秒回零 ——
        if (blastKick) {
            blastKick = false;
            if (blastOn) blast = 1f;
        }
        blast *= (float) Math.exp(-dt * 5.2f);
        if (blast < 0.002f) blast = 0f;

        // —— 安静收拢：连续 8 秒没声音才收，出声立刻散开（收得慢、散得快）——
        boolean quietOn = (fun & 16) != 0;
        // 只有"确实接着一个音源"时才累计安静时间：没开采集的桌面不该被当成安静而缩起来
        if (stale && AudioHub.active) quietSec += dt; else quietSec = 0f;
        float calmTarget = (quietOn && quietSec > 10f) ? 1f : 0f;
        float tauQ = calmTarget > calm ? 1.6f : 0.45f;
        calm += (calmTarget - calm) * (1f - (float) Math.exp(-dt / tauQ));

        float shrink = Math.min(1f, charge * 0.85f + calm * 0.32f);   // 两个来源叠加，封顶 1；安静那条幅度减半，别再压成一盘饼

        if (spin) {
            float sp = 0.02f + 0.85f * Math.min(1f, en * 1.2f);   // rad/s，最快约 7 秒一圈
            rotAngle += sp * dt;
            if (rotAngle > 6.28318f) rotAngle -= 6.28318f;
        } else {
            rotAngle += (0f - rotAngle) * Math.min(1f, dt * 2.2f);
        }

        int beat = AudioHub.beatSeq;
        boolean beatNow = beat != lastBeat;
        if (beatNow) {
            lastBeat = beat;
        }
        float pctNow = layout == 1 ? gridRingPct : ringPct;   // 网格用它自己那条亮度
        boolean spikeMode = layout == 1 && (gridDist == 2 || gridDist == 3);
        if (spikeMode) {
            // 光环模式两张卡在这一档里才是真的起作用：
            //   经典（ringFull=false）→ 每根刺各发一道，8 道叠着扫
            //   全程（ringFull=true） → 场上只允许一道，散干净才发下一道
            ringOneByOne = ringFull;
            if (ringOneByOne) {
                boolean any = false;
                for (int i = 0; i < RING_N; i++) {
                    if (ringInt[i] > 0.002f) {
                        any = true;
                        break;
                    }
                }
                if (!any && pendRing && pctNow > 0f && !stale) {
                    ringRad[0] = 0.03f;
                    ringInt[0] = pctNow;
                    ringPx[0] = pendRingX;
                    ringPz[0] = pendRingZ;
                    ringAge[0] = 0f;
                    ringLife[0] = pendRingLife;
                }
                if (!any) pendRing = false;
            }
            for (int k = 0; k < RING_N; k++) {
                if (ringInt[k] <= 0.002f) continue;
                // 1) 半径跟着寿命进度走：寿命就是那根刺落地所需的时间
                ringAge[k] += dt;
                float u = ringAge[k] / Math.max(0.20f, ringLife[k]);
                if (u >= 1f) {
                    ringInt[k] = 0f;
                    ringRad[k] = RING_OUT;
                    continue;
                }
                ringRad[k] = 0.03f + (RING_OUT - 0.03f) * u;
                // 2) 亮度二次淡出（不是拖到最后一下才归零）：
                //    u=0.3 还剩 49%、u=0.6 剩 16%、u=0.85 只剩 2%，肉眼上早就没了
                float fade = 1f - u;
                float inK = Math.min(1f, u / 0.10f);          // 起头 10% 内淡入，出生不闪
                ringInt[k] = pctNow * fade * fade * inK;
            }
        } else if (!ringFull) {
            // 旧行为：每来一次重音就在圆心再起一道，靠固定衰减自己消失
            if (beatNow && pctNow > 0.0f && !stale) {
                ringR = 0.05f;
                ringS = pctNow;
            }
            ringR += 0.022f;
            ringS *= 0.988f;
            if (ringS < 0.01f) {
                ringS = 0.0f;
            }
            pendingBeat = false;
        } else {
            // 全程扩散：一道环匀速推到外缘、到边缘刚好归零；飞行途中来的重音先记账，
            // 等这一道散完立刻发下一道，绝不叠着走
            if (ringS <= 0.001f) {
                if ((beatNow || pendingBeat) && pctNow > 0.0f && !stale) {
                    ringR = 0.05f;
                    ringS = pctNow;
                }
                pendingBeat = false;
            } else {
                if (beatNow) {
                    pendingBeat = true;
                }
                ringR += RING_SPEED * dt;
                float k = 1.0f - Math.min(1.0f, ringR / RING_OUT);
                ringS = pctNow * (float) Math.pow(k, 0.85f);   // 越往外越淡，到边缘正好 0
                if (ringR >= RING_OUT) {
                    ringR = RING_OUT;
                    ringS = 0.0f;
                }
            }
        }

        updateSpikes(dt, snapNow);

        // 自定义背景照片：铺满全屏、保比例 center-crop、压暗 0.55 让柱子仍然立得住
        if (photoTex > 0 && progPhoto != 0 && !fillOn) {   // 铺满时不画照片（要的就是看不到壁纸）
            GLES20.glDisable(GLES20.GL_DEPTH_TEST);
            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glUseProgram(progPhoto);
            float as = h == 0 ? 1f : (float) w / (float) h;
            float sx = 1f, sy = 1f, ox = 0f, oy = 0f;
            if (photoAspect > as) {
                sx = as / photoAspect;             // 图比屏宽 → 裁左右
                ox = (1f - sx) * 0.5f;
            } else {
                sy = photoAspect / as;             // 图比屏窄 → 裁上下
                oy = (1f - sy) * 0.5f;
            }
            GLES20.glUniform1i(pTex, 0);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, photoTex);
            GLES20.glUniform2f(pUvScale, sx, sy);
            GLES20.glUniform2f(pUvOff, ox, oy);
            GLES20.glUniform1f(pDim, 0.55f);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, bgVbo);
            GLES20.glEnableVertexAttribArray(pBgPos);
            GLES20.glVertexAttribPointer(pBgPos, 2, GLES20.GL_FLOAT, false, 8, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(pBgPos);
            GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        }

        // 背景辉光：香槟金/古铜金才点亮，其余风格 amp=0 等于纯暗底；
        // 有照片时不画（辉光是不透明底，会把照片整块盖掉）
        if (style >= 2 && photoTex <= 0) {
            GLES20.glDisable(GLES20.GL_DEPTH_TEST);
            GLES20.glDisable(GLES20.GL_BLEND);
            GLES20.glUseProgram(progBg);
            GLES20.glUniform1f(bStyle, style);
            GLES20.glUniform1f(bAspect, h == 0 ? 1f : (float) w / (float) h);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, bgVbo);
            GLES20.glEnableVertexAttribArray(aBgPos);
            GLES20.glVertexAttribPointer(aBgPos, 2, GLES20.GL_FLOAT, false, 8, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
            GLES20.glDisableVertexAttribArray(aBgPos);
            GLES20.glEnable(GLES20.GL_DEPTH_TEST);
        }

        // 地面：默认不画。之前那块带同心圈的亮盘就是"底座"，去掉后柱子直接从暗底里长出来
        if (FLOOR_ON || fillOn) {
            GLES20.glUseProgram(progFloor);
            GLES20.glUniformMatrix4fv(fMVP, 1, false, vp, 0);
            GLES20.glUniform1f(fTime, time);
            GLES20.glUniform1f(fFill, fillOn ? 1f : 0f);
            GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, floorVbo);
            GLES20.glEnableVertexAttribArray(fPos);
            GLES20.glVertexAttribPointer(fPos, 2, GLES20.GL_FLOAT, false, 8, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4);
        }

        // 立柱
        GLES20.glUseProgram(progPillar);
        GLES20.glUniformMatrix3fv(uHueMat, 1, false, hueMat, 0);
        GLES20.glUniform1f(uSat, tintSat / 100f);
        GLES20.glUniform3fv(uGradA, 1, gradA, 0);
        GLES20.glUniform3fv(uGradB, 1, gradB, 0);
        GLES20.glUniform1f(uGradOn, gradOn ? 1f : 0f);
        GLES20.glUniform1f(uGridOn, layout == 1 ? 1f : 0f);
        GLES20.glUniform2f(uGridCell, gridCellW, gridCellH);
        GLES20.glUniform1f(uGridPlane, 0f);   // 三档网格都躺在水平面上，交换轴的分支不用
        GLES20.glUniform1f(uGrid, layout == 1 ? 1f : 0f);
        GLES20.glUniformMatrix4fv(uMVP, 1, false, vp, 0);
        GLES20.glUniform1fv(uB, 8, bands, 0);
        GLES20.glUniform1f(uSens, sens);
        GLES20.glUniform1f(uWidth, width * (fillOn && layout == 0 ? fillK : 1f));
        boolean fillGridNow = fillOn && layout == 1;
        GLES20.glUniform1f(uFillGrid, fillGridNow ? 1f : 0f);
        GLES20.glUniform1f(uFogN, FILL_FAR * 0.72f);
        GLES20.glUniform1f(uFogF, fillGridNow ? FILL_FAR : 0f);
        GLES20.glUniform1f(uT, time);
        GLES20.glUniform1f(uStyle, style);
        GLES20.glUniform1f(uStep, STEP);
        GLES20.glUniform1f(uHNorm, 0.588f);   // 两风格共用同一条高度归一，颜色梯度一致
        GLES20.glUniform1f(uFlip, rise == 1 ? 1f : 0f);
        boolean gr = layout == 1;
        // 尖刺：只有「网格 + 尖刺档」才让 shader 走这一支，其它情况传 0，保证旧观感一点不变
        GLES20.glUniform1f(uSpikeOn, (gr && (gridDist == 2 || gridDist == 3)) ? 1f : 0f);
        GLES20.glUniform1f(uSpikeOnly, (gr && gridDist == 3) ? 1f : 0f);
        // 网格专属趣味（位掩码 32/64/128），圆盘位为 0 时天然不生效
        GLES20.glUniform1f(uChk, (fun & 32) != 0 ? 1f : 0f);
        GLES20.glUniform1f(uScan, (fun & 64) != 0 ? 1f : 0f);
        GLES20.glUniform1f(uFlash, (fun & 128) != 0 ? 1f : 0f);
        // 把「还在飞的」尖刺压到数组前面：既少传一大截 uniform，也让着色器能提前 break。
        // 顺序不影响结果 —— 每格取的是所有刺的最大贡献。
        int live = 0;
        for (int i = 0; i < SPIKE_N; i++) {
            if (spikeH[i] <= 0.0001f) {
                continue;
            }
            spikeUp[live * 3] = spikeX[i];
            spikeUp[live * 3 + 1] = spikeZ[i];
            spikeUp[live * 3 + 2] = spikeH[i];
            live++;
        }
        if (live > 0) {
            GLES20.glUniform3fv(uSpike, live, spikeUp, 0);
        }
        GLES20.glUniform1f(uSpikeN, live);
        GLES20.glUniform1f(uRot, gr ? 0f : rotAngle);   // 网格没有中轴，不跟着转
        GLES20.glUniform4f(uRip, rip[0], rip[1], Math.max(0f, rip[2]), ripAmp);   // 网格也接涟漪
        GLES20.glUniform1f(uShrink, gr ? 0f : shrink);   // 必须在 glUseProgram(progPillar) 之后设
        GLES20.glUniform1f(uBlast, gr ? 0f : blast * 0.9f);
        GLES20.glUniform2f(uSlide, gr ? 0f : slideX * slideOn, gr ? 0f : slideZ * slideOn);
        GLES20.glUniform3f(uSodium, 1.0f, 0.58f, 0.10f);
        GLES20.glUniform3f(uLight, 0.30f, 0.88f, 0.36f);
        // 网格模式先不放光环（用户说光环/涟漪晚点再更新）
        GLES20.glUniform4f(uRing, ringR, ringS, 0f, 0f);   // 单环只服务圆盘/旧网格
        for (int i = 0; i < RING_N; i++) {                 // 8 道环：(半径, 亮度, 圆心x, 圆心z)
            ringBuf[i * 4] = ringRad[i];
            ringBuf[i * 4 + 1] = ringInt[i];
            ringBuf[i * 4 + 2] = ringPx[i];
            ringBuf[i * 4 + 3] = ringPz[i];
        }
        GLES20.glUniform4fv(uRing4, RING_N, ringBuf, 0);
        GLES20.glUniform3f(uEye, px, camEyeY, camEyeZ);

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, pillarVbo);
        int stride = STRIDE * 4;
        GLES20.glEnableVertexAttribArray(aBase);
        GLES20.glVertexAttribPointer(aBase, 2, GLES20.GL_FLOAT, false, stride, 0);
        GLES20.glEnableVertexAttribArray(aMisc);
        GLES20.glVertexAttribPointer(aMisc, 3, GLES20.GL_FLOAT, false, stride, 8);
        GLES20.glEnableVertexAttribArray(aSize2);
        GLES20.glVertexAttribPointer(aSize2, 2, GLES20.GL_FLOAT, false, stride, 20);

        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, pillarVertCount);

        // 尘埃
        GLES20.glEnable(GLES20.GL_BLEND);
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE);
        GLES20.glDepthMask(false);
        GLES20.glUseProgram(progDust);
        GLES20.glUniformMatrix4fv(dMVP, 1, false, vp, 0);
        GLES20.glUniform1f(dTime, time);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, dustVbo);
        GLES20.glEnableVertexAttribArray(dSeed);
        GLES20.glVertexAttribPointer(dSeed, 3, GLES20.GL_FLOAT, false, 12, 0);
        GLES20.glDrawArrays(GLES20.GL_POINTS, 0, 190);
        GLES20.glDepthMask(true);
        GLES20.glDisable(GLES20.GL_BLEND);

        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
    }

    private int makeBuffer(float[] data) {
        FloatBuffer b = ByteBuffer.allocateDirect(data.length * 4)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        b.put(data).position(0);
        int[] ids = new int[1];
        GLES20.glGenBuffers(1, ids, 0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, ids[0]);
        GLES20.glBufferData(GLES20.GL_ARRAY_BUFFER, data.length * 4, b, GLES20.GL_STATIC_DRAW);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        return ids[0];
    }

    private int buildProgram(String vs, String fs) {
        int v = compile(GLES20.GL_VERTEX_SHADER, vs);
        int f = compile(GLES20.GL_FRAGMENT_SHADER, fs);
        int p = GLES20.glCreateProgram();
        GLES20.glAttachShader(p, v);
        GLES20.glAttachShader(p, f);
        GLES20.glLinkProgram(p);
        int[] ok = new int[1];
        GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0);
        if (ok[0] == 0) {
            throw new RuntimeException("link: " + GLES20.glGetProgramInfoLog(p));
        }
        return p;
    }

    private int compile(int type, String src) {
        int s = GLES20.glCreateShader(type);
        GLES20.glShaderSource(s, src);
        GLES20.glCompileShader(s);
        int[] ok = new int[1];
        GLES20.glGetShaderiv(s, GLES20.GL_COMPILE_STATUS, ok, 0);
        if (ok[0] == 0) {
            throw new RuntimeException("shader: " + GLES20.glGetShaderInfoLog(s));
        }
        return s;
    }
}