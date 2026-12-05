/* Web 工作台入口。浏览器地址只选择已知页面，资源来自制品内部。 */
package researchradar;

import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.config.annotation.ResourceHandlerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** 将 SPA 页面和哈希资源暴露在同源地址，MVC 继续负责全部 API 错误。 */
@Configuration(proxyBeanMethods = false)
@RestController
class WebWorkbench implements WebMvcConfigurer {
    /** @return 仅为已知客户端路由提供同一份生产 HTML */
    @GetMapping(value = {"/", "/library", "/candidates", "/candidates/{id:[0-9]+}", "/scans", "/scan-console", "/my-research", "/runs",
            "/runs/{id:[A-Za-z0-9+.-]+}", "/literature", "/research", "/resources", "/resources/{id:[0-9]+}", "/settings", "/ai", "/papers", "/papers/{key}/{version:[0-9]+}"}, produces = MediaType.TEXT_HTML_VALUE)
    ClassPathResource index() { return new ClassPathResource("workbench/index.html"); }

    /** @param registry MVC 注册表，唯一目录限定在构件内的 Vite assets 子目录 */
    @Override public void addResourceHandlers(ResourceHandlerRegistry registry) {
        registry.addResourceHandler("/assets/**").addResourceLocations("classpath:/workbench/assets/");
    }
}
