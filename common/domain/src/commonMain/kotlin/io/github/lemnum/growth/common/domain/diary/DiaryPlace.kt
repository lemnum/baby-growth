package io.github.lemnum.growth.common.domain.diary

import io.github.lemnum.growth.common.domain.shared.DomainException

/** 地点入参（发布 / 编辑共用）：四列原样传入，归一化与校验由 [DiaryPlace.normalize] 完成。 */
data class DiaryPlaceInput(
    val name: String?,
    val address: String?,
    val latitude: Double?,
    val longitude: Double?,
)

/**
 * 日记地点值对象：保证"有地点就至少有 name，且经纬度成对且在合法范围内"。
 *
 * <p>四条规则：
 * 1. 整体为 null 或四个字段都空 → null（这条不标地点 / 清掉原地点）；
 * 2. 名称空但地址有值 → 用地址顶替名称，保证展示端永远有字可显示；
 * 3. 名称与地址都空但有坐标 → 1000（没名字的地点画不出来，也不该落库）；
 * 4. 经纬度必须成对、有限且在合法范围内 → 否则 1000（半对坐标打开地图必然失败）。
 */
data class DiaryPlace(
    val name: String,
    val address: String?,
    val latitude: Double?,
    val longitude: Double?,
) {
    companion object {
        const val MAX_NAME = 100
        const val MAX_ADDRESS = 200

        private fun trimToNull(value: String?): String? {
            if (value == null) return null
            val trimmed = value.trim()
            return if (trimmed.isEmpty()) null else trimmed
        }

        /** 归一化 + 校验；整体为空返回 null。 */
        @JvmStatic
        fun normalize(input: DiaryPlaceInput?): DiaryPlace? {
            if (input == null) {
                return null
            }
            var name = trimToNull(input.name)
            val address = trimToNull(input.address)
            val lat = input.latitude
            val lng = input.longitude
            if (name == null && address == null && lat == null && lng == null) {
                return null
            }
            if (name == null) {
                name = address
            }
            if (name == null) {
                throw DomainException.validation(1000, "地点名称不能为空")
            }
            if (name.length > MAX_NAME) {
                throw DomainException.validation(1000, "地点名称最多 $MAX_NAME 个字")
            }
            if (address != null && address.length > MAX_ADDRESS) {
                throw DomainException.validation(1000, "地点地址最多 $MAX_ADDRESS 个字")
            }
            if (lat == null || lng == null || !lat.isFinite() || !lng.isFinite()
                || lat < -90.0 || lat > 90.0 || lng < -180.0 || lng > 180.0
            ) {
                throw DomainException.validation(1000, "地点坐标不合法")
            }
            return DiaryPlace(name, address, lat, lng)
        }
    }
}
