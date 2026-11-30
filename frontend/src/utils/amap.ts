declare global {
  interface Window {
    AMap: any
    _amapLoadPromise?: Promise<void>
  }
}

export function loadAmap(): Promise<void> {
  if (window.AMap) return Promise.resolve()
  if (window._amapLoadPromise) return window._amapLoadPromise

  const key = import.meta.env.VITE_AMAP_KEY
  const securityCode = import.meta.env.VITE_AMAP_SECURITY_CODE
  if (!key) return Promise.reject(new Error('请在 .env 中配置 VITE_AMAP_KEY'))

  if (securityCode) {
    (window as any)._AMapSecurityConfig = { securityJsCode: securityCode }
  }

  window._amapLoadPromise = new Promise<void>((resolve, reject) => {
    const script = document.createElement('script')
    script.src = `https://webapi.amap.com/maps?v=2.0&key=${key}&plugin=AMap.MoveAnimation`
    script.onload = () => resolve()
    script.onerror = () => {
      window._amapLoadPromise = undefined
      reject(new Error('高德地图 JS API 加载失败'))
    }
    document.head.appendChild(script)
  })

  return window._amapLoadPromise
}

export async function geocodeAddress(address: string): Promise<{ lon: string; lat: string } | null> {
  const key = import.meta.env.VITE_AMAP_SERVICE_KEY || import.meta.env.VITE_AMAP_KEY
  if (!key) throw new Error('请在 .env 中配置 VITE_AMAP_SERVICE_KEY')

  const url = `https://restapi.amap.com/v3/geocode/geo?key=${key}&address=${encodeURIComponent(address)}&output=JSON`
  const res = await fetch(url)
  if (!res.ok) throw new Error('地理编码请求失败')

  const data = await res.json()
  if (data.status !== '1' || parseInt(data.count) === 0) return null

  const [lon, lat] = data.geocodes[0].location.split(',')
  return { lon, lat }
}

export interface AmapRouteResult {
  points: Array<{ lon: string; lat: string }>
  distance: number
  duration: number
}

export function haversineMeters(lon1: number, lat1: number, lon2: number, lat2: number): number {
  const R = 6371000
  const toRad = (d: number) => (d * Math.PI) / 180
  const dLat = toRad(lat2 - lat1)
  const dLon = toRad(lon2 - lon1)
  const a =
    Math.sin(dLat / 2) ** 2 +
    Math.cos(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.sin(dLon / 2) ** 2
  return R * 2 * Math.atan2(Math.sqrt(a), Math.sqrt(1 - a))
}

export function resampleRoute(
  rawPoints: Array<{ lon: string; lat: string }>,
  stepMeters: number,
): Array<{ lon: string; lat: string }> {
  if (rawPoints.length < 2 || stepMeters <= 0) return rawPoints

  const sampled: Array<{ lon: string; lat: string }> = [rawPoints[0]]
  let accumulated = 0

  for (let i = 1; i < rawPoints.length; i++) {
    const prev = rawPoints[i - 1]
    const curr = rawPoints[i]
    const segLen = haversineMeters(
      parseFloat(prev.lon), parseFloat(prev.lat),
      parseFloat(curr.lon), parseFloat(curr.lat),
    )

    let remaining = segLen
    let t = 0

    while (accumulated + remaining >= stepMeters) {
      const need = stepMeters - accumulated
      t += need / segLen
      sampled.push({
        lon: (parseFloat(prev.lon) + t * (parseFloat(curr.lon) - parseFloat(prev.lon))).toFixed(7),
        lat: (parseFloat(prev.lat) + t * (parseFloat(curr.lat) - parseFloat(prev.lat))).toFixed(7),
      })
      remaining -= need
      accumulated = 0
    }
    accumulated += remaining
  }

  return sampled
}

export async function planDrivingRoute(
  origin: { lon: string; lat: string },
  destination: { lon: string; lat: string },
): Promise<AmapRouteResult> {
  const key = import.meta.env.VITE_AMAP_SERVICE_KEY || import.meta.env.VITE_AMAP_KEY
  if (!key) throw new Error('请在 .env 中配置 VITE_AMAP_SERVICE_KEY')

  const url =
    `https://restapi.amap.com/v3/direction/driving` +
    `?key=${key}` +
    `&origin=${origin.lon},${origin.lat}` +
    `&destination=${destination.lon},${destination.lat}` +
    `&policy=0&output=JSON`

  const res = await fetch(url)
  if (!res.ok) throw new Error('路径规划请求失败')

  const data = await res.json()
  if (data.status !== '1') throw new Error(data.info || '路径规划失败')

  const path = data.route?.paths?.[0]
  if (!path) throw new Error('无法获取路线数据')

  const points: Array<{ lon: string; lat: string }> = []
  for (const step of path.steps as any[]) {
    for (const pair of (step.polyline as string).split(';')) {
      const [lon, lat] = pair.split(',')
      if (lon && lat) points.push({ lon, lat })
    }
  }

  return {
    points,
    distance: parseInt(path.distance),
    duration: parseInt(path.duration),
  }
}

// ── 行政区 / 逆地理编码 / 坐标推算（多订单发起用） ──────────────────

function serviceKey(): string {
  const key = import.meta.env.VITE_AMAP_SERVICE_KEY || import.meta.env.VITE_AMAP_KEY
  if (!key) throw new Error('请在 .env 中配置 VITE_AMAP_SERVICE_KEY')
  return key
}

/** 高德对空字段返回 []，统一压成字符串 */
function amapStr(v: unknown): string {
  if (typeof v === 'string') return v
  if (Array.isArray(v)) return ''
  return v == null ? '' : String(v)
}

export interface DistrictNode {
  name: string
  adcode: string
  level: string
  center: { lon: string; lat: string }
  children: DistrictNode[]
}

function toDistrictNode(raw: any): DistrictNode {
  const [lon = '', lat = ''] = amapStr(raw.center).split(',')
  return {
    name: amapStr(raw.name),
    adcode: amapStr(raw.adcode),
    level: amapStr(raw.level),
    center: { lon, lat },
    children: Array.isArray(raw.districts) ? raw.districts.map(toDistrictNode) : [],
  }
}

/**
 * 行政区查询。keywords 传空取全国，subdistrict 控制下钻层级。
 * 返回匹配节点本身（含 children），例：fetchDistrict('江苏省') → 省节点 + 13 个地市。
 */
export async function fetchDistrict(keywords = '', subdistrict = 1): Promise<DistrictNode | null> {
  const url =
    `https://restapi.amap.com/v3/config/district?key=${serviceKey()}` +
    `&keywords=${encodeURIComponent(keywords)}&subdistrict=${subdistrict}&extensions=base`
  const res = await fetch(url)
  if (!res.ok) throw new Error('行政区查询请求失败')
  const data = await res.json()
  if (data.status !== '1') throw new Error(data.info || '行政区查询失败')
  const first = data.districts?.[0]
  return first ? toDistrictNode(first) : null
}

export interface RegeoResult {
  address: string
  adcode: string
  province: string
  city: string
  district: string
}

/** 逆地理编码：坐标 → 结构化地址（adcode 即县区代码） */
export async function regeoPoint(lon: string, lat: string): Promise<RegeoResult | null> {
  const url =
    `https://restapi.amap.com/v3/geocode/regeo?key=${serviceKey()}` +
    `&location=${lon},${lat}&extensions=base&radius=1000&output=JSON`
  const res = await fetch(url)
  if (!res.ok) throw new Error('逆地理编码请求失败')
  const data = await res.json()
  if (data.status !== '1') throw new Error(data.info || '逆地理编码失败')

  const regeo = data.regeocode
  const address = amapStr(regeo?.formatted_address)
  const comp = regeo?.addressComponent
  if (!address || !comp) return null

  return {
    address,
    adcode: amapStr(comp.adcode),
    province: amapStr(comp.province),
    city: amapStr(comp.city) || amapStr(comp.province),
    district: amapStr(comp.district),
  }
}

/** 从起点按方位角（0=正北，顺时针）推算 distanceMeters 外的坐标 */
export function offsetPoint(
  lon: string,
  lat: string,
  distanceMeters: number,
  bearingDeg: number,
): { lon: string; lat: string } {
  const rad = (bearingDeg * Math.PI) / 180
  const lat0 = parseFloat(lat)
  const lon0 = parseFloat(lon)
  const dLat = (distanceMeters * Math.cos(rad)) / 111320
  const dLon = (distanceMeters * Math.sin(rad)) / (111320 * Math.cos((lat0 * Math.PI) / 180))
  return { lon: (lon0 + dLon).toFixed(6), lat: (lat0 + dLat).toFixed(6) }
}

/** 在以 center 为圆心、radiusMeters 为半径的圆内均匀取一个随机点 */
export function randomPointInCircle(
  center: { lon: string; lat: string },
  radiusMeters: number,
): { lon: string; lat: string } {
  const distance = radiusMeters * Math.sqrt(Math.random())
  return offsetPoint(center.lon, center.lat, distance, Math.random() * 360)
}

/** 驾车里程与直线距离的经验比值，用于给目的地推算一个起始直线距离 */
const ROAD_FACTOR = 1.3
/** 驾车里程与目标里程的允许偏差 */
const MILEAGE_TOLERANCE = 0.15
/** 高德 Web 服务有 QPS 限制，连续调用之间留个间隔 */
const AMAP_GAP_MS = 120
const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms))

/** 随机终点最多换几个方向（每个方向最多 4 次规划），与后端 AmapService.DEST_ROUNDS 一致 */
const DEST_ROUNDS = 3

/**
 * 从起点按目标里程反推一个目的地，用驾车路径规划校正到 ±15% 以内，返回点、实际驾车里程和逆地理结果。
 * 多订单发起的 pickDestination 与 H5 模拟给无目的地的单（搭电/换胎等）造随机终点都共用它。
 * 一个方向缩放到头仍差得远（起点在景区 / 湖边 / 路网稀疏，实测钟山风景区 5 km 只找到 1 km），换个方向重来，
 * 最多 DEST_ROUNDS 个方向，取全程最接近目标的——与后端 AmapService.pickDestination 同一算法。
 */
export async function pickDestination(
  origin: { lon: string; lat: string },
  targetKm: number,
): Promise<{ point: { lon: string; lat: string }; km: number; geo: RegeoResult }> {
  let bearing = Math.random() * 360
  let best: { point: { lon: string; lat: string }; km: number } | null = null
  const close = (km: number) => km > 0 && Math.abs(km - targetKm) / targetKm <= MILEAGE_TOLERANCE

  for (let round = 0; round < DEST_ROUNDS; round++) {
    let straightMeters = (targetKm * 1000) / ROAD_FACTOR
    for (let attempt = 0; attempt < 4; attempt++) {
      const candidate = offsetPoint(origin.lon, origin.lat, straightMeters, bearing)
      let actualKm: number
      try {
        const route = await planDrivingRoute(origin, candidate)
        actualKm = route.distance / 1000
      } catch {
        // 该方向无可行驾车路线（跨江、越界等），换个方位角再试
        bearing = (bearing + 90 + Math.random() * 90) % 360
        await sleep(AMAP_GAP_MS)
        continue
      }
      await sleep(AMAP_GAP_MS)

      if (!best || Math.abs(actualKm - targetKm) < Math.abs(best.km - targetKm)) {
        best = { point: candidate, km: actualKm }
      }
      if (close(actualKm)) break

      const ratio = actualKm > 0 ? Math.min(Math.max(targetKm / actualKm, 0.3), 3) : 2
      // 直线放到目标的 3 倍还不够，这个方向没救了
      straightMeters = Math.min(targetKm * 3000, Math.max(300, straightMeters * ratio))
    }
    if (best && close(best.km)) break
    bearing = (bearing + 100 + Math.random() * 160) % 360
  }

  if (!best) throw new Error('目的地生成失败：该起点几个方向都规划不出驾车路线')

  const geo = await regeoPoint(best.point.lon, best.point.lat)
  await sleep(AMAP_GAP_MS)
  if (!geo?.address || !geo.adcode) throw new Error('目的地生成失败：逆地理编码无结果')

  return { point: best.point, km: best.km, geo }
}
