import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonSyntaxException;

import javax.servlet.ServletException;
import javax.servlet.annotation.MultipartConfig;
import javax.servlet.annotation.WebServlet;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.Part;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;

@WebServlet("/albums/*")
@MultipartConfig(
        fileSizeThreshold = 1024 * 1024,      // 1 MB
        maxFileSize = 1024 * 1024 * 10,       // 10 MB
        maxRequestSize = 1024 * 1024 * 15     // 15 MB
)
public class AlbumServlet extends HttpServlet {
    private final Gson gson = new Gson();

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse resp)
            throws ServletException, IOException {
        resp.setContentType("application/json");
        resp.setCharacterEncoding("UTF-8");

        // 1. 校验 URL 路径必须是 /albums（不能带多余子路径）
        String pathInfo = req.getPathInfo();
        if (pathInfo != null && !pathInfo.equals("/")) {
            sendError(resp, HttpServletResponse.SC_BAD_REQUEST, "Invalid POST path");
            return;
        }

        try {
            // 2. 校验 image 文件Part
            Part imagePart = req.getPart("image");
            if (imagePart == null || imagePart.getSize() == 0) {
                sendError(resp, HttpServletResponse.SC_BAD_REQUEST, "Missing or empty image file");
                return;
            }
            long imageSize = imagePart.getSize();

            // 3. 读取并校验 profile JSON Part
            Part profilePart = req.getPart("profile");
            if (profilePart == null) {
                sendError(resp, HttpServletResponse.SC_BAD_REQUEST, "Missing profile part");
                return;
            }
            String profileJson;
            try (InputStream is = profilePart.getInputStream()) {
                profileJson = new String(is.readAllBytes(), StandardCharsets.UTF_8);
            }

            JsonObject profileObj = gson.fromJson(profileJson, JsonObject.class);
            if (profileObj == null ||
                    !profileObj.has("artist") ||
                    !profileObj.has("title") ||
                    !profileObj.has("year")) {
                sendError(resp, HttpServletResponse.SC_BAD_REQUEST, "Invalid profile fields");
                return;
            }

            // 4. 返回固定 albumID 和图片字节大小
            JsonObject result = new JsonObject();
            result.addProperty("albumID", "1");
            result.addProperty("imageSize", String.valueOf(imageSize));
            resp.setStatus(HttpServletResponse.SC_OK);
            resp.getWriter().write(gson.toJson(result));

        } catch (JsonSyntaxException e) {
            sendError(resp, HttpServletResponse.SC_BAD_REQUEST, "Malformed JSON in profile");
        } catch (Exception e) {
            sendError(resp, HttpServletResponse.SC_BAD_REQUEST, "Invalid multipart request: " + e.getMessage());
        }
    }

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse resp)
            throws ServletException, IOException {
        resp.setContentType("application/json");
        resp.setCharacterEncoding("UTF-8");

        String pathInfo = req.getPathInfo(); // 期望格式: "/1"
        if (pathInfo == null || pathInfo.length() <= 1) {
            sendError(resp, HttpServletResponse.SC_BAD_REQUEST, "Missing albumID in path");
            return;
        }

        String albumID = pathInfo.substring(1);
        if (albumID.contains("/")) {
            sendError(resp, HttpServletResponse.SC_BAD_REQUEST, "Invalid albumID format");
            return;
        }

        JsonObject album = new JsonObject();
        album.addProperty("artist", "Sex Pistols");
        album.addProperty("title", "Never Mind The Bollocks!");
        album.addProperty("year", "1977");
        resp.setStatus(HttpServletResponse.SC_OK);
        resp.getWriter().write(gson.toJson(album));
    }

    private void sendError(HttpServletResponse resp, int status, String message) throws IOException {
        JsonObject err = new JsonObject();
        err.addProperty("msg", message);
        resp.setStatus(status);
        resp.getWriter().write(gson.toJson(err));
    }
}