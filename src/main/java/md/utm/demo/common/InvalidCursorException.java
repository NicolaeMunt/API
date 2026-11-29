package md.utm.demo.common;

public class InvalidCursorException extends RuntimeException {
    public InvalidCursorException() {
        super("Invalid or expired cursor");
    }
}
