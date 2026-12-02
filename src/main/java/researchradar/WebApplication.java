/* Web 入口：为只读 API 建立独立的 Spring 容器，与 CLI 的 Main 分别打包启动。 */
package researchradar;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

/** 自动配置提供 MVC、Tomcat 和 Jackson 3。显式导入只读业务类，便于核对服务能执行哪些操作。 */
@SpringBootConfiguration(proxyBeanMethods = false)
@EnableAutoConfiguration
@Import({WebController.class, WebService.class, WebErrors.class})
public class WebApplication {
    /** @param args Spring 启动参数，例如 --server.port=8081 */
    public static void main(String[] args) {
        SpringApplication.run(WebApplication.class, args);
    }

    /** @return 读取既有 RADAR_DB 环境变量的仓库；首次请求才打开 JDBC 连接 */
    @Bean
    WebRepository repository() {
        return new WebRepository(System.getenv());
    }
}
