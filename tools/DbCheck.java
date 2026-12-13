import java.sql.*;

/** 检查老库迁移：玩家数据列是否已经补上。 */
public class DbCheck {
    public static void main(String[] args) throws Exception {
        String db = args[0];
        try (Connection c = DriverManager.getConnection("jdbc:sqlite:" + db);
             Statement st = c.createStatement();
             ResultSet rs = st.executeQuery("PRAGMA table_info(litebrawl_profiles)")) {
            StringBuilder sb = new StringBuilder();
            while (rs.next()) {
                sb.append(rs.getString("name")).append(' ');
            }
            System.out.println("列: " + sb.toString().trim());
            System.out.println("含 cosmetics: "
                    + sb.toString().contains("cosmetics"));
            System.out.println("含 quiver_bonus: "
                    + sb.toString().contains("quiver_bonus"));
            System.out.println("含 pending_items: "
                    + sb.toString().contains("pending_items"));
        }
    }
}
