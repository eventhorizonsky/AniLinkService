package xyz.ezsky.anilink.service;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;
import xyz.ezsky.anilink.model.entity.MatchStatus;
import xyz.ezsky.anilink.model.vo.DashboardStatsVO;
import xyz.ezsky.anilink.model.vo.SystemInfoVO;
import xyz.ezsky.anilink.repository.AnimeRepository;
import xyz.ezsky.anilink.repository.DanmakuRecordRepository;
import xyz.ezsky.anilink.repository.MediaFileRepository;
import xyz.ezsky.anilink.repository.MediaLibraryRepository;
import xyz.ezsky.anilink.repository.MediaSubtitleRepository;
import xyz.ezsky.anilink.repository.ResourceRssSubscriptionRepository;
import xyz.ezsky.anilink.repository.UserRepository;

import java.lang.management.ManagementFactory;
import java.lang.management.MemoryMXBean;
import java.lang.management.OperatingSystemMXBean;
import java.net.InetAddress;
import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.List;

/**
 * 系统信息服务
 */
@Service
public class SystemInfoService {
    
    private final javax.sql.DataSource dataSource;
    private final Environment environment;
    
    @Autowired
    private AnimeRepository animeRepository;

    @Autowired
    private MediaFileRepository mediaFileRepository;

    @Autowired
    private MediaSubtitleRepository mediaSubtitleRepository;

    @Autowired
    private DanmakuRecordRepository danmakuRecordRepository;

    @Autowired
    private ResourceRssSubscriptionRepository resourceRssSubscriptionRepository;

    @Autowired
    private MediaLibraryRepository mediaLibraryRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private MediaMatchQueueManager mediaMatchQueueManager;

    /** 视为"未匹配"的匹配状态：从未匹配过 + 尝试匹配但无结果 + 用户手动设为未匹配 */
    private static final List<MatchStatus> UNMATCHED_STATUSES =
            Arrays.asList(MatchStatus.UNMATCHED, MatchStatus.NO_MATCH_FOUND, MatchStatus.MANUALLY_UNMATCHED);
    
    @Autowired
    public SystemInfoService(javax.sql.DataSource dataSource, Environment environment) {
        this.dataSource = dataSource;
        this.environment = environment;
    }

    /**
     * 获取看板统计数据
     */
    public DashboardStatsVO getDashboardStats() {
        DashboardStatsVO vo = new DashboardStatsVO();
        vo.setAnimeCount(animeRepository.count());
        // 已忽略文件不计入媒体库看板与占用空间
        vo.setMediaFileCount(mediaFileRepository.countByMatchStatusNot(MatchStatus.IGNORED));
        vo.setSubtitleCount(mediaSubtitleRepository.count());
        vo.setDanmakuCount(danmakuRecordRepository.count());
        vo.setRssSubscriptionCount(resourceRssSubscriptionRepository.count());
        vo.setRssEnabledCount(resourceRssSubscriptionRepository.countByEnabledTrue());
        vo.setLibraryCount(mediaLibraryRepository.count());
        vo.setUserCount(userRepository.count());
        vo.setMatchedCount(mediaFileRepository.countByMatchStatus(MatchStatus.MATCHED));
        vo.setUnmatchedCount(mediaFileRepository.countByMatchStatusIn(UNMATCHED_STATUSES));
        vo.setPendingMatchQueueCount((long) mediaMatchQueueManager.getQueueSize());
        vo.setMediaTotalSizeBytes(mediaFileRepository.sumFileSizeExcludingStatus(MatchStatus.IGNORED));
        return vo;
    }
    
    /**
     * 获取系统信息
     */
    public SystemInfoVO getSystemInfo() {
        // 获取操作系统信息
        OperatingSystemMXBean osBean = ManagementFactory.getOperatingSystemMXBean();
        String osName = System.getProperty("os.name");
        String osVersion = System.getProperty("os.version");
        String osArch = System.getProperty("os.arch");
        Integer availableProcessors = osBean.getAvailableProcessors();
        
        // 获取JVM内存信息
        Runtime runtime = Runtime.getRuntime();
        long maxMemory = runtime.maxMemory() / (1024 * 1024);
        long totalMemory = runtime.totalMemory() / (1024 * 1024);
        long freeMemory = runtime.freeMemory() / (1024 * 1024);
        
        // 获取Java信息
        String javaVersion = System.getProperty("java.version");
        String javaVendor = System.getProperty("java.vendor");
        
        // 获取系统运行时间
        long uptimeSeconds = ManagementFactory.getRuntimeMXBean().getUptime() / 1000;
        
        // 获取服务器IP和主机名
        String serverIp = getServerIp();
        String hostname = getHostname();
        
        // 获取数据库信息
        String[] dbInfo = getDatabaseInfo();
        String dbType = dbInfo[0];
        String dbVersion = dbInfo[1];
        
        // 获取Liquibase信息
        Boolean liquibaseEnabled = environment.getProperty("spring.liquibase.enabled", Boolean.class, true);
        Integer liquibaseChangeSets = 0;
        Boolean liquibaseInitialized = false;
        String liquibaseLastExecuted = null;
        
        if (liquibaseEnabled && dataSource != null) {
            try (Connection connection = dataSource.getConnection()) {
                // 检查databasechangelog表是否存在
                if (isTableExists(connection, "databasechangelog")) {
                    // 获取变更集数量
                    liquibaseChangeSets = getChangeSetCount(connection);
                    // 获取最后执行时间
                    liquibaseLastExecuted = getLastExecutedTime(connection);
                    // 检查是否有执行记录
                    liquibaseInitialized = liquibaseChangeSets > 0;
                }
            } catch (Exception e) {
                liquibaseInitialized = false;
            }
        }
        
        return new SystemInfoVO(
            dbType, dbVersion, serverIp, hostname,
            osName, osVersion, osArch,
            availableProcessors, maxMemory, totalMemory, freeMemory,
            javaVersion, javaVendor, uptimeSeconds,
            liquibaseEnabled, liquibaseChangeSets, liquibaseInitialized, liquibaseLastExecuted
        );
    }
    
    /**
     * 检查表是否存在
     */
    private boolean isTableExists(Connection connection, String tableName) throws Exception {
        DatabaseMetaData metaData = connection.getMetaData();

        if (tableExists(metaData, null, null, tableName)) {
            return true;
        }
        if (tableExists(metaData, null, null, tableName.toLowerCase())) {
            return true;
        }
        if (tableExists(metaData, null, null, tableName.toUpperCase())) {
            return true;
        }

        String currentSchema = connection.getSchema();
        if (currentSchema != null && !currentSchema.isBlank()) {
            if (tableExists(metaData, null, currentSchema, tableName)) {
                return true;
            }
            if (tableExists(metaData, null, currentSchema, tableName.toLowerCase())) {
                return true;
            }
            if (tableExists(metaData, null, currentSchema, tableName.toUpperCase())) {
                return true;
            }
        }

        return false;
    }

    private boolean tableExists(DatabaseMetaData metaData, String catalog, String schema, String tableName) throws Exception {
        try (ResultSet rs = metaData.getTables(catalog, schema, tableName, new String[]{"TABLE"})) {
            return rs.next();
        }
    }
    
    /**
     * 获取变更集数量
     */
    private int getChangeSetCount(Connection connection) throws Exception {
        String sql = "SELECT COUNT(*) FROM databasechangelog";
        try (PreparedStatement stmt = connection.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {
            if (rs.next()) {
                return rs.getInt(1);
            }
        }
        return 0;
    }
    
    /**
     * 获取最后执行时间
     */
    private String getLastExecutedTime(Connection connection) throws Exception {
        String sql = "SELECT MAX(dateexecuted) FROM databasechangelog";
        try (PreparedStatement stmt = connection.prepareStatement(sql);
             ResultSet rs = stmt.executeQuery()) {
            if (rs.next()) {
                java.sql.Timestamp timestamp = rs.getTimestamp(1);
                if (timestamp != null) {
                    SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss");
                    return sdf.format(new Date(timestamp.getTime()));
                }
            }
        }
        return null;
    }
    
    /**
     * 获取服务器IP地址
     */
    private String getServerIp() {
        try {
            return InetAddress.getLocalHost().getHostAddress();
        } catch (Exception e) {
            return "未知";
        }
    }
    
    /**
     * 获取主机名
     */
    private String getHostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            return "未知";
        }
    }
    
    /**
     * 获取数据库信息
     */
    private String[] getDatabaseInfo() {
        try {
            if (dataSource == null) {
                return new String[]{"未知", "未知"};
            }
            
            String className = dataSource.getClass().getName();
            String dbType = "未知";
            String dbVersion = "未知";
            
            try (Connection connection = dataSource.getConnection()) {
                String url = connection.getMetaData().getURL();
                
                if (url != null) {
                    if (url.contains("mysql")) {
                        dbType = "MySQL";
                        try {
                            java.sql.DatabaseMetaData metaData = connection.getMetaData();
                            dbVersion = metaData.getDatabaseProductVersion();
                        } catch (Exception ignored) {}
                    } else if (url.contains("postgresql")) {
                        dbType = "PostgreSQL";
                        try {
                            java.sql.DatabaseMetaData metaData = connection.getMetaData();
                            dbVersion = metaData.getDatabaseProductVersion();
                        } catch (Exception ignored) {}
                    } else if (url.contains("h2")) {
                        dbType = "H2";
                        try {
                            java.sql.DatabaseMetaData metaData = connection.getMetaData();
                            dbVersion = metaData.getDatabaseProductVersion();
                        } catch (Exception ignored) {}
                    } else if (url.contains("oracle")) {
                        dbType = "Oracle";
                        try {
                            java.sql.DatabaseMetaData metaData = connection.getMetaData();
                            dbVersion = metaData.getDatabaseProductVersion();
                        } catch (Exception ignored) {}
                    } else if (url.contains("sqlserver")) {
                        dbType = "SQL Server";
                        try {
                            java.sql.DatabaseMetaData metaData = connection.getMetaData();
                            dbVersion = metaData.getDatabaseProductVersion();
                        } catch (Exception ignored) {}
                    } else if (url.contains("sqlite")) {
                        dbType = "SQLite";
                        try {
                            java.sql.DatabaseMetaData metaData = connection.getMetaData();
                            dbVersion = metaData.getDatabaseProductVersion();
                        } catch (Exception ignored) {}
                    }
                }
            }
            
            return new String[]{dbType, dbVersion};
        } catch (Exception e) {
            return new String[]{"获取失败", "获取失败"};
        }
    }
}
