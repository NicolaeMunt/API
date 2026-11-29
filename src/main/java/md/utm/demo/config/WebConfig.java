package md.utm.demo.config;

import java.util.List;

import org.springframework.context.annotation.Configuration;
import org.springframework.http.MediaType;
import org.springframework.web.HttpMediaTypeNotAcceptableException;
import org.springframework.web.accept.ContentNegotiationStrategy;
import org.springframework.web.accept.HeaderContentNegotiationStrategy;
import org.springframework.web.context.request.NativeWebRequest;
import org.springframework.web.servlet.config.annotation.ContentNegotiationConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration(proxyBeanMethods = false)
public class WebConfig implements WebMvcConfigurer {

    @Override
    public void configureContentNegotiation(ContentNegotiationConfigurer configurer) {
        configurer.strategies(List.of(new BrowsersGetJson()));
    }

    /**
     * Browsers send {@code Accept: text/html,application/xhtml+xml,application/xml;q=0.9,*}{@code /*;q=0.8}.
     * The API can't produce HTML, and XML (0.9) outranks the wildcard that
     * covers JSON (0.8), so browsers would get XML. Any request that accepts
     * text/html is treated as a browser and gets JSON. Clients that ask for
     * XML explicitly ({@code Accept: application/xml}) still get XML.
     */
    static final class BrowsersGetJson implements ContentNegotiationStrategy {

        private final HeaderContentNegotiationStrategy header = new HeaderContentNegotiationStrategy();

        @Override
        public List<MediaType> resolveMediaTypes(NativeWebRequest request)
                throws HttpMediaTypeNotAcceptableException {
            List<MediaType> accepted = header.resolveMediaTypes(request);
            boolean browser = accepted.stream().anyMatch(MediaType.TEXT_HTML::equalsTypeAndSubtype);
            return browser ? List.of(MediaType.APPLICATION_JSON) : accepted;
        }
    }
}
