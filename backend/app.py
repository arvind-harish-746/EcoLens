from flask import Flask

from routes.analyze import analyze_bp

app = Flask(__name__)
app.register_blueprint(analyze_bp)


@app.route("/health")
def health():
    return {"status": "ok"}


if __name__ == "__main__":
    app.run(host="0.0.0.0", port=5001, debug=True)
