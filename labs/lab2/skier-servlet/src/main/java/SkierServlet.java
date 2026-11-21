import javax.servlet.ServletException;
import javax.servlet.http.HttpServlet;
import javax.servlet.http.HttpServletRequest;
import javax.servlet.http.HttpServletResponse;
import java.io.BufferedReader;
import java.io.IOException;
import java.util.Arrays;

public class SkierServlet extends HttpServlet {

    @Override
    protected void doGet(HttpServletRequest req, HttpServletResponse res) throws ServletException, IOException {
        res.setContentType("application/json");
        String urlPath = req.getPathInfo();

        if (urlPath == null || urlPath.isEmpty()) {
            res.setStatus(HttpServletResponse.SC_NOT_FOUND);
            res.getWriter().write("{\"message\": \"missing parameters\"}");
            return;
        }

        String[] urlParts = urlPath.split("/");
        if (!isUrlValid(urlParts)) {
            res.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            res.getWriter().write("{\"message\": \"invalid url path\"}");
        } else {
            res.setStatus(HttpServletResponse.SC_OK);
            // 回显解析出的 URL 参数
            res.getWriter().write("{\"status\": \"It works!\", \"params\": \"" + Arrays.toString(urlParts) + "\"}");
        }
    }

    @Override
    protected void doPost(HttpServletRequest req, HttpServletResponse res) throws ServletException, IOException {
        res.setContentType("application/json");
        String urlPath = req.getPathInfo();

        if (urlPath == null || urlPath.isEmpty()) {
            res.setStatus(HttpServletResponse.SC_NOT_FOUND);
            res.getWriter().write("{\"message\": \"missing parameters\"}");
            return;
        }

        String[] urlParts = urlPath.split("/");
        if (!isUrlValid(urlParts)) {
            res.setStatus(HttpServletResponse.SC_BAD_REQUEST);
            res.getWriter().write("{\"message\": \"invalid url path\"}");
            return;
        }

        // 读取 POST 的 JSON Request Body
        StringBuilder sb = new StringBuilder();
        try (BufferedReader reader = req.getReader()) {
            String line;
            while ((line = reader.readLine()) != null) {
                sb.append(line);
            }
        }

        res.setStatus(HttpServletResponse.SC_CREATED); // POST 成功通常返回 201
        res.getWriter().write("{\"message\": \"POST received\", \"urlParams\": \"" + Arrays.toString(urlParts) + "\", \"body\": " + (sb.length() > 0 ? sb.toString() : "{}") + "}");
    }

    // 校验格式: /{resortID}/seasons/{seasonID}/days/{dayID}/skiers/{skierID}
    // split("/") 后长度为 8: ["", "12", "seasons", "2019", "days", "1", "skiers", "123"]
    private boolean isUrlValid(String[] urlParts) {
        if (urlParts.length != 8) {
            return false;
        }
        if (!"seasons".equals(urlParts[2]) || !"days".equals(urlParts[4]) || !"skiers".equals(urlParts[6])) {
            return false;
        }
        try {
            Integer.parseInt(urlParts[1]); // resortID
            Integer.parseInt(urlParts[3]); // seasonID
            int day = Integer.parseInt(urlParts[5]); // dayID (1-366)
            Integer.parseInt(urlParts[7]); // skierID
            return day >= 1 && day <= 366;
        } catch (NumberFormatException e) {
            return false;
        }
    }
}