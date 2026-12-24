package com.rescue.service;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;

/** 单任务模拟页的「历史路线」，落在 {@code saved_route} 表（启动时建表），所有账号共用 */
@Slf4j
@Component
public class SavedRouteStore {

    /** 字段名就是接口返回的 JSON 字段名 */
    public record SavedRoute(String routeId, String name, Point origin, Point destination) {}

    /** 坐标是 GCJ-02，照页面传来的字符串原样存 */
    public record Point(String address, String lon, String lat) {}

    private final JdbcTemplate jdbc;

    public SavedRouteStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @PostConstruct
    void init() {
        try {
            jdbc.execute("CREATE TABLE IF NOT EXISTS saved_route ("
                    + "route_id VARCHAR(40) PRIMARY KEY, "
                    + "name TEXT NOT NULL, "
                    + "origin_address TEXT, origin_lon VARCHAR(40) NOT NULL, origin_lat VARCHAR(40) NOT NULL, "
                    + "dest_address TEXT, dest_lon VARCHAR(40) NOT NULL, dest_lat VARCHAR(40) NOT NULL, "
                    + "created_at TIMESTAMPTZ NOT NULL DEFAULT NOW())");
        } catch (DataAccessException e) {
            log.warn("saved_route 表不可用，历史路线存不了: {}", e.getMessage());
        }
    }

    /** 新存的在前 */
    public List<SavedRoute> list() {
        return jdbc.query("SELECT * FROM saved_route ORDER BY created_at DESC, route_id DESC", (rs, i) -> new SavedRoute(
                rs.getString("route_id"), rs.getString("name"),
                new Point(rs.getString("origin_address"), rs.getString("origin_lon"), rs.getString("origin_lat")),
                new Point(rs.getString("dest_address"), rs.getString("dest_lon"), rs.getString("dest_lat"))));
    }

    public void add(SavedRoute r) {
        jdbc.update("INSERT INTO saved_route (route_id, name, origin_address, origin_lon, origin_lat, dest_address, dest_lon, dest_lat) "
                        + "VALUES (?,?,?,?,?,?,?,?)",
                r.routeId(), r.name(), r.origin().address(), r.origin().lon(), r.origin().lat(),
                r.destination().address(), r.destination().lon(), r.destination().lat());
    }

    public void delete(String routeId) {
        jdbc.update("DELETE FROM saved_route WHERE route_id=?", routeId);
    }
}
