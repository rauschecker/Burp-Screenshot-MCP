package burp;

import burp.api.montoya.MontoyaApi;
import com.burpscreenshot.ExtensionController;

public final class BurpExtension implements burp.api.montoya.BurpExtension {
    @Override
    public void initialize(MontoyaApi api) {
        api.extension().setName("Screenshot MCP");
        ExtensionController controller = new ExtensionController(api);
        api.extension().registerUnloadingHandler(controller::close);
        controller.initialize();
    }
}
